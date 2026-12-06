"""Process-wide scheduling and context reuse for the ASTC encoder."""

import os
import threading
from concurrent.futures import ThreadPoolExecutor, wait
from contextlib import contextmanager


def astc_thread_limit():
    try:
        cpu_count = len(os.sched_getaffinity(0))
    except (AttributeError, OSError):
        cpu_count = os.cpu_count()
    return max(1, min(8, cpu_count or 4))


class AstcRuntime:
    def __init__(self, thread_limit):
        self.thread_limit = thread_limit
        self.texture_limit = min(4, max(1, thread_limit // 2))
        self.textures = ThreadPoolExecutor(
            max_workers=self.texture_limit, thread_name_prefix="bd2-texture",
            initializer=self._mark_texture_worker,
        )
        self._native = ThreadPoolExecutor(
            max_workers=thread_limit, thread_name_prefix="bd2-astc",
        )
        self._local = threading.local()
        self._condition = threading.Condition()
        self._free_threads = thread_limit
        self._planned_textures = 0
        self._direct_textures = 0
        self._cache_lock = threading.Lock()
        self._idle = []
        self._idle_threads = 0
        self._closed = False

    def _mark_texture_worker(self):
        self._local.is_texture_worker = True

    @contextmanager
    def plan_textures(self, count):
        with self._condition:
            self._planned_textures += count
        try:
            yield
        finally:
            with self._condition:
                self._planned_textures -= count

    @contextmanager
    def reserve_threads(self, allow_parallel):
        direct = not getattr(self._local, "is_texture_worker", False)
        threads = 0
        try:
            with self._condition:
                self._direct_textures += direct
                self._condition.wait_for(lambda: self._free_threads > 0)
                active = min(self.texture_limit, self._planned_textures) + self._direct_textures
                fair_share = max(1, self.thread_limit // max(1, active))
                threads = min(fair_share, self._free_threads) if allow_parallel else 1
                self._free_threads -= threads
            yield threads
        finally:
            with self._condition:
                self._direct_textures -= direct
                self._free_threads += threads
                self._condition.notify_all()

    def run_team(self, threads, compress):
        if threads == 1:
            return (compress(0),)

        # All slots are reserved before submission. Do not enter C until every
        # worker is queued, even if the executor cannot start another thread.
        launch = threading.Event()
        started = False

        def run(index):
            launch.wait()
            if started:
                return compress(index)

        pending = []
        try:
            for index in range(threads):
                pending.append(self._native.submit(run, index))
            started = True
            launch.set()
            return tuple(future.result() for future in pending)
        finally:
            launch.set()
            wait(pending)

    def take_context(self, key):
        # Removing an idle entry grants this caller an exclusive lease.
        with self._cache_lock:
            for index in range(len(self._idle) - 1, -1, -1):
                idle_key, context = self._idle[index]
                if idle_key == key:
                    self._idle.pop(index)
                    self._idle_threads -= key[-1]
                    return context
        return None

    def recycle_context(self, key, context):
        evicted = []
        with self._cache_lock:
            if self._closed:
                evicted.append((key, context))
            else:
                self._idle.append((key, context))
                self._idle_threads += key[-1]
                while len(self._idle) > self.texture_limit or self._idle_threads > self.thread_limit:
                    old_key, old_context = self._idle.pop(0)
                    self._idle_threads -= old_key[-1]
                    evicted.append((old_key, old_context))
        for (lib, *_), context in evicted:
            lib.astcenc_context_free(context)

    def close(self):
        self.textures.shutdown(wait=True)
        self._native.shutdown(wait=True)
        with self._cache_lock:
            self._closed = True
            idle, self._idle = self._idle, []
            self._idle_threads = 0
        for (lib, *_), context in idle:
            lib.astcenc_context_free(context)
