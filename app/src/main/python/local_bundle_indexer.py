"""本地游戏 bundle 扫描索引：把「资产名 → bundle」的映射建起来。

为什么需要它：mod 的文件名要落到游戏 bundle 才能替换。catalog 里登记的
是资源地址（assets/asset/character/…），与 bundle 内对象的 m_Name 对不
上，所以得把游戏目录里的 bundle 逐个解开，读出每个对象的 m_Name。

三步式 API（Shizuku 提供只读文件描述符，Python 只管解析）：
  check_scan_needed()  对照缓存给出需要重扫的 bundle 清单
  scan_single_bundle() 扫一个 fd:N 或临时路径上的 __data
  finalize_scan()      合并缓存 + 新扫结果，落盘最终索引

mod 能替换的只有骨架与立绘，其余 bundle（UI/音效/场景/字体）扫了也匹配
不上——catalog 预筛能把 1780 个 bundle 砍到 309 个（拷贝量 14.47GB →
4.19GB）。catalog 不可用时退回全量扫描，宁可慢也不能认不出 mod。
"""
import gc
import glob
import io
import json
import os
import threading
import time

_UnityPy = None
_unitypy_init_lock = threading.Lock()

INDEX_SCHEMA_VERSION = 3
_SCAN_BUFFER_SIZE = 256 * 1024
_SCAN_GC_INTERVAL = 64

# 只扫 m_Name 有意义的三类对象，跳过 Transform/Material/Shader 等的 obj.read()
SCAN_TYPES = frozenset({"Texture2D", "TextAsset", "Sprite"})

# Texture2D/Sprite 的 m_Name 无扩展名，补上 .png 对齐 unpacker 的导出习惯
_EXTENSION_MAP = {"Texture2D": ".png", "Sprite": ".png"}

# 一次扫描会话的状态：check_scan_needed 填充，scan_single_bundle 更新，
# finalize_scan 消费后清空
_scan_state = None
_scan_state_lock = threading.Lock()
# Serialize snapshots through the atomic replacement, not just the final rename.
_scan_write_lock = threading.RLock()


def _ensure_unitypy():
    """懒加载 UnityPy 并配置回退版本号（bundle 内无版本头时的兜底）。"""
    global _UnityPy
    if _UnityPy is None:
        with _unitypy_init_lock:
            if _UnityPy is None:
                from UnityPy.helpers import TypeTreeHelper
                TypeTreeHelper.read_typetree_boost = False
                import UnityPy
                UnityPy.config.FALLBACK_UNITY_VERSION = '2022.3.22f1'
                _UnityPy = UnityPy
    return _UnityPy


def _read_name_fast(obj):
    """直接从原始字节读 m_Name，跳过完整反序列化。

    Texture2D/TextAsset/Sprite 的 m_Name 都是第一个序列化字段，
    Unity 字符串布局是 [int32 长度][UTF-8][4 字节对齐填充]。
    只读名字就能跳过贴图数据、脚本文本、网格 —— 那是数据量的大头。
    """
    try:
        obj.reset()
        return obj.reader.read_aligned_string()
    except Exception:
        try:
            return getattr(obj.read(), "m_Name", None)
        except Exception:
            return None


def _scan_bundle_file(file_path):
    if isinstance(file_path, str) and file_path.startswith("fd:"):
        fd = int(file_path[3:])
        with io.FileIO(fd, "rb", closefd=False) as raw:
            raw.seek(0)
            # UnityPy expects a string name even for streams; FileIO(fd).name is an int.
            raw.name = "__data"
            with io.BufferedReader(raw, buffer_size=_SCAN_BUFFER_SIZE) as stream:
                return _scan_bundle_source(stream)
    with open(file_path, "rb", buffering=_SCAN_BUFFER_SIZE) as stream:
        return _scan_bundle_source(stream, path=os.path.dirname(file_path))


class _RemoteRangeFile(io.RawIOBase):
    """基于远端按区间读取回调的可 seek 只读流（内置跨 seek 头部+滑动窗口缓存），
    配合 metadata_only_scan 实现无线调试零拷落盘扫描，避免 EndianBinaryReader.Length
    反复 seek(0, 2) 冲刷 BufferedReader 造成重复拉取。"""

    _WINDOW_BYTES = 256 * 1024

    def __init__(self, range_reader, file_size: int):
        super().__init__()
        self._reader = range_reader
        self._size = int(file_size)
        self._pos = 0
        self._head_data = None
        self._win_offset = -1
        self._win_data = b""
        self.name = "__data"

    def readable(self):
        return True

    def seekable(self):
        return True

    def seek(self, offset, whence=io.SEEK_SET):
        if whence == io.SEEK_SET:
            target = offset
        elif whence == io.SEEK_CUR:
            target = self._pos + offset
        elif whence == io.SEEK_END:
            target = self._size + offset
        else:
            raise ValueError(f"invalid whence: {whence}")
        if target < 0:
            raise ValueError("negative seek")
        self._pos = min(target, self._size)
        return self._pos

    def tell(self):
        return self._pos

    def _serve_from_window(self, win_start: int, win_data: bytes, n: int):
        if not win_data:
            return None
        win_end = win_start + len(win_data)
        if win_start <= self._pos < win_end:
            rel = self._pos - win_start
            return win_data[rel : rel + n]
        return None

    def readinto(self, b):
        remaining = self._size - self._pos
        if remaining <= 0:
            return 0
        n = min(len(b), remaining)
        data = None
        if self._head_data is not None:
            data = self._serve_from_window(0, self._head_data, n)
        if data is None and self._win_offset >= 0:
            data = self._serve_from_window(self._win_offset, self._win_data, n)
        if data is None:
            fetch_off = self._pos
            fetch_len = min(max(n, self._WINDOW_BYTES), self._size - fetch_off)
            chunk = self._reader.readRange(fetch_off, fetch_len)
            if chunk is None:
                raise OSError(f"Remote range read failed at offset={fetch_off} len={fetch_len}")
            fetched = bytes(chunk)
            if not fetched:
                return 0
            if fetch_off == 0 and self._head_data is None:
                self._head_data = fetched
            else:
                self._win_offset = fetch_off
                self._win_data = fetched
            data = fetched[:n]
        count = min(len(data), len(b))
        memoryview(b)[:count] = data[:count]
        self._pos += count
        return count

    def read(self, size=-1):
        if size is None or size < 0:
            size = self._size - self._pos
        if size <= 0 or self._pos >= self._size:
            return b""
        target = min(size, self._size - self._pos)
        out = bytearray(target)
        mv = memoryview(out)
        filled = 0
        while filled < target:
            n = self.readinto(mv[filled:])
            if not n:
                break
            filled += n
        return bytes(mv[:filled])


def _scan_bundle_source(source, **load_options):
    """解开一个 bundle，返回其中全部资产名（小写、去重、排序）。

    只遍历 SCAN_TYPES 里的对象类型，名字用快速读取；启用 metadata_only_scan
    跳过 .resS/.resource 像素流块的读盘与解压。
    """
    from mod_diagnostics import ensure_python_tempdir
    ensure_python_tempdir()
    unitypy = _ensure_unitypy()
    from UnityPy.files.BundleFile import metadata_only_scan
    with metadata_only_scan(True):
        env = unitypy.load(source, **load_options)
    try:
        names = set()
        for obj in env.objects:
            type_name = obj.type.name
            if type_name not in SCAN_TYPES:
                continue
            raw = _read_name_fast(obj)
            if not raw:
                continue
            name = raw.strip().lower()
            if not name:
                continue
            ext = _EXTENSION_MAP.get(type_name, "")
            if ext and not name.endswith(ext):
                name += ext
            names.add(name)
        return sorted(names)
    finally:
        _close_spill_files(env)


def _close_spill_files(env):
    # UnityPy's lazy resource windows retain the decompression scratch file until GC.
    pending = [env]
    while pending:
        entry = pending.pop()
        spill = getattr(entry, "_spill_file", None)
        if spill is not None:
            spill.close()
        files = getattr(entry, "files", None)
        if isinstance(files, dict):
            pending.extend(files.values())


def _load_existing_cache(cache_path):
    """读磁盘上的索引缓存；schema 不符/损坏返回 None。"""
    try:
        if os.path.isfile(cache_path):
            with open(cache_path, "r", encoding="utf-8") as f:
                data = json.load(f)
            if data.get("schemaVersion") == INDEX_SCHEMA_VERSION:
                return data
    except Exception:
        pass
    return None


# ---------------------------------------------------------------------------
# catalog 交叉信息（复用 catalog_parser 的 Catalog）
# ---------------------------------------------------------------------------

def _parse_catalog_data(output_dir):
    """从盘上最新的 catalog 解出 (download_names, bundle → 资源地址列表)。

    给两处用：catalog 预筛（哪些 bundle 与 mod 相关）与歧义消解
    （同名资产出现在多个 bundle 时按 catalog 评分挑最像的）。
    catalog 文件不存在或解析失败返回 ({}, {})。
    """
    catalogs = glob.glob(os.path.join(output_dir, "catalog_*.json"))
    if not catalogs:
        return {}, {}
    catalog_path = max(catalogs, key=os.path.getmtime)
    try:
        with open(catalog_path, 'r', encoding='utf-8') as f:
            content = json.load(f)
    except Exception as e:
        print(f"Error parsing catalog data: {e}")
        return {}, {}

    try:
        from catalog_parser import Catalog
    except ImportError:
        return {}, {}

    catalog = Catalog(content)
    if not catalog.bundles:
        return {}, {}

    download_names = {}
    for info in catalog.bundles.values():
        name = info.get('bundle_name')
        if name:
            download_names[str(name)] = str(info.get('download_key') or '')

    # bundle → 资源地址列表（bundle entry 自身除外，按依赖链归属）
    bundle_to_keys = {}
    for i in range(len(catalog.entries)):
        if i in catalog.bundles:
            continue
        key = catalog.primary_key_of(i)
        if not isinstance(key, str):
            continue
        bundle = catalog.bundle_of(i)
        if bundle and bundle.get('bundle_name'):
            bundle_to_keys.setdefault(bundle['bundle_name'], []).append(key.lower())
    return download_names, bundle_to_keys


def _relevant_bundles_from_catalog(output_dir):
    """catalog 预筛：只留装着骨架/立绘的 bundle。catalog 不可用返回 None。

    **已知会误杀**：spine 资产装在哪只有 bundle 内 m_Name 说了算，
    timeline/storypack/localpacktitle 类 bundle 的 catalog 地址不含
    illust/skeletondata，预筛会把它们连同里面的 illust_special24.skel
    一起剔除。仅 check_scan_needed(full_scan=False) 时使用，不是默认。"""
    try:
        _, bundle_to_keys = _parse_catalog_data(output_dir)
    except Exception:
        return None
    if not bundle_to_keys:
        return None

    relevant = set()
    for bundle_name, keys in bundle_to_keys.items():
        if any(("skeletondata" in k or "illust" in k) for k in keys):
            relevant.add(bundle_name)
    # 条目太少说明 catalog 格式变了或解析出错，不敢据此裁剪
    if len(relevant) < 20:
        return None
    return relevant


# ---------------------------------------------------------------------------
# 三步式扫描 API
# ---------------------------------------------------------------------------

def check_scan_needed(output_dir, bundle_list_json, full_scan=True):
    """Step 1：对照缓存，给出需要重扫的 bundle 名单（JSON 串）。

    bundle_list_json 是 Kotlin 经 Shizuku 从游戏 Shared/ 拿到的目录清单：
    [{"name": bundle名, "hash": 哈希目录名}, ...]。哈希没变的直接复用缓存
    扫描结果。

    默认全量扫描（full_scan=True）。此前默认走 catalog 预筛（只扫地址含
    illust/skeletondata 的 bundle），但 spine 资产实际装在哪个 bundle 里
    只有 bundle 内 m_Name 说了算 —— timeline / storypack / localpacktitle
    这类 bundle 的 catalog 地址一个关键词都不含，预筛把它们剔除后索引里
    永远查不到这些名字（表现为剧情/好感类 mod 永远 UNKNOWN）。预筛的
    收益只是首次扫描少拷 ~14GB，代价是认不出用户的 mod，不值。

    预筛保留为 full_scan=False 的可选路径：扫描代价敏感、只装角色立绘类
    mod 的用户可以显式选择。缓存机制两种模式下照旧 —— 首次全量只付一次，
    之后游戏更新只重扫哈希变化的 bundle。
    """
    global _scan_state

    bundle_list = json.loads(bundle_list_json) if isinstance(bundle_list_json, str) else bundle_list_json

    cache_path = os.path.join(output_dir, "local_bundle_index.json")
    existing = _load_existing_cache(cache_path)
    cached_bundles = existing.get("scannedBundles", {}) if existing else {}

    relevant = None if full_scan else _relevant_bundles_from_catalog(output_dir)

    needs_scan = []
    still_valid = {}
    skipped_irrelevant = 0

    for item in bundle_list:
        name, hash_ = item["name"], item["hash"]
        cached = cached_bundles.get(name)
        if cached and "error" not in cached and cached.get("hash") == hash_:
            still_valid[name] = cached
        elif relevant is not None and name not in relevant:
            skipped_irrelevant += 1
        else:
            needs_scan.append(name)

    if skipped_irrelevant:
        print(f"catalog 预筛跳过 {skipped_irrelevant} 个与 mod 无关的 bundle，"
              f"待扫 {len(needs_scan)} 个")

    with _scan_state_lock:
        _scan_state = {
            "output_dir": output_dir,
            "all_bundle_hashes": {item["name"]: item["hash"] for item in bundle_list},
            "cached": still_valid,
            "scanned": {},
        }

    return json.dumps(needs_scan)


def scan_single_bundle(bundle_name, bundle_hash, temp_data_path, progress_callback=None):
    """Step 2：扫描 fd:N 或临时路径上的 __data。返回 (成功, 资产数, 消息)。

    Kotlin 持有 fd，直到这里返回。失败也记进状态（error 字段），
    但同一 bundle 的临时文件重试可覆盖这条记录。
    """
    return _record_bundle_scan(
        bundle_name,
        bundle_hash,
        lambda: _scan_bundle_file(temp_data_path),
        progress_callback,
    )


def scan_single_bundle_ranges(bundle_name, bundle_hash, file_size, range_reader, progress_callback=None):
    """Step 2 零拷远端变体：直接从按区间拉取的流扫描元数据块，无需整包落盘。"""
    def _scan():
        with _RemoteRangeFile(range_reader, file_size) as stream:
            return _scan_bundle_source(stream)

    return _record_bundle_scan(bundle_name, bundle_hash, _scan, progress_callback)


def _record_bundle_scan(bundle_name, bundle_hash, scan_fn, progress_callback=None):
    with _scan_state_lock:
        state = _scan_state
    if state is None:
        return False, 0, "No scan in progress. Call check_scan_needed first."

    try:
        assets = scan_fn()
    except Exception as e:
        info = {"hash": bundle_hash, "assets": [], "error": str(e)}
        result = False, 0, str(e)
        progress = f"Failed {bundle_name}: {e}"
    else:
        info = {"hash": bundle_hash, "assets": assets}
        result = True, len(assets), f"OK: {len(assets)} assets"
        progress = f"Scanned {bundle_name}: {len(assets)} assets"

    with _scan_state_lock:
        if _scan_state is not state:
            return False, 0, "Scan session changed."
        scanned = state["scanned"]
        first_result = bundle_name not in scanned
        scanned[bundle_name] = info
        collect = first_result and len(scanned) % _SCAN_GC_INTERVAL == 0

    if collect:
        gc.collect()
    if progress_callback:
        progress_callback(progress)
    return result


def _score_bundle_for_asset(asset_name, catalog_keys):
    """按 catalog 资源地址给 bundle 打分（越高越像装着这个资产）。

    文件名精确命中 100 分；词干出现在文件名段 50+len；出现在整条地址里
    10+len。"""
    stem = asset_name.rsplit('.', 1)[0] if '.' in asset_name else asset_name
    best = 0
    for key in catalog_keys:
        filename = key.rsplit('/', 1)[-1]
        if filename == asset_name:
            return 100
        if stem in filename:
            best = max(best, 50 + len(stem))
        elif stem in key:
            best = max(best, 10 + len(stem))
    return best


def _get_latest_catalog_mtime(output_dir):
    """最新 catalog_*.json 的 mtime，没有则 0。"""
    catalogs = glob.glob(os.path.join(output_dir, "catalog_*.json"))
    if not catalogs:
        return 0
    try:
        return os.path.getmtime(max(catalogs, key=os.path.getmtime))
    except OSError:
        return 0


def _apply_catalog_disambiguation(index_data, output_dir):
    """（重）算 catalogAssetToBundle：多 bundle 命中的资产按 catalog 挑最像的。

    在加载时也重算一次，保证消解结果反映盘上最新的 catalog（即便扫描
    那会儿 catalog 还没下载）。顺带刷新 scannedBundles 里的 downloadName。
    返回 (歧义资产数, 消解数)。
    """
    asset_to_bundles = index_data.get("assetToBundles", {})
    download_names, bundle_to_keys = _parse_catalog_data(output_dir)

    # downloadName 无实际消费方（Kotlin 只读 hash/assets），填充只为对齐旧索引结构
    for bundle_name, info in index_data.get("scannedBundles", {}).items():
        info["downloadName"] = download_names.get(bundle_name, "")

    # bundle 名 → catalog keys 只对扫过的 bundle 有用，先按需建索引
    catalog_asset_to_bundle = {}
    ambiguous = resolved = 0
    for asset_name, bundle_list in asset_to_bundles.items():
        if len(bundle_list) <= 1:
            continue
        ambiguous += 1
        best_bundle, best_score = None, 0
        for bundle_name in bundle_list:
            score = _score_bundle_for_asset(asset_name, bundle_to_keys.get(bundle_name, []))
            if score > best_score:
                best_score, best_bundle = score, bundle_name
        if best_bundle:
            catalog_asset_to_bundle[asset_name] = best_bundle
            resolved += 1

    index_data["catalogAssetToBundle"] = catalog_asset_to_bundle
    return ambiguous, resolved


def _write_index_atomic(output_dir, index):
    """索引落盘，原子替换：先写临时文件再 os.rename。

    真机上扫描进程会被系统杀（LMK/厂商省电），写到一半死掉不能留下半截
    JSON —— _load_existing_cache 会判废整份索引，一次完整扫描（或一次
    checkpoint 攒下的进度）全部归零，重扫又从第一个 bundle 开始。
    """
    path = os.path.join(output_dir, "local_bundle_index.json")
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(index, f, ensure_ascii=False, separators=(",", ":"))
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)


def _snapshot_scan_state():
    with _scan_state_lock:
        state = _scan_state
        if state is None:
            return None
        return state, state["cached"].copy(), state["scanned"].copy()


def _completed_bundles(cached, scanned, bundle_order):
    # Preserve serial-scan ordering for ties during asset-to-bundle resolution.
    entries = dict(cached)
    entries.update((name, scanned[name]) for name in bundle_order if name in scanned)
    entries.update((name, info) for name, info in scanned.items() if name not in bundle_order)
    # Finalization adds catalog metadata to each entry; do not mutate the scan state.
    return {name: info.copy() for name, info in entries.items() if "error" not in info}


def checkpoint_scan(output_dir):
    """把在途扫描的已扫结果合并落盘（断点续扫）。返回 (成功, 消息)。

    真机上全量扫描 20–40 分钟，进程被杀是常态而非例外；此前已扫结果只在
    _scan_state 内存里，finalize_scan 前不落盘，一死全部归零。本函数把
    cached+scanned 写成一份合法索引（schema 与 finalize 一致），下次
    check_scan_needed 按哈希缓存跳过已扫的，从断点继续。

    与 finalize_scan 的差别：不做 catalog 歧义消解（加载时会重算，见
    _apply_catalog_disambiguation），也不清 _scan_state —— 扫描继续跑。
    没有在途扫描时是安全的空操作（Kotlin 侧按固定间隔调，不必判断时机）。
    """
    with _scan_write_lock:
        return _checkpoint_scan_locked(output_dir)


def _checkpoint_scan_locked(output_dir):
    snapshot = _snapshot_scan_state()
    if snapshot is None:
        return True, "No scan in progress."

    try:
        state, cached, scanned = snapshot
        all_bundles = _completed_bundles(cached, scanned, state["all_bundle_hashes"])

        asset_to_bundles = {}
        for bundle_name, info in all_bundles.items():
            for asset_name in info.get("assets", []):
                bundles = asset_to_bundles.setdefault(asset_name, [])
                if bundle_name not in bundles:
                    bundles.append(bundle_name)

        os.makedirs(output_dir, exist_ok=True)
        index = {
            "schemaVersion": INDEX_SCHEMA_VERSION,
            "scannedAt": int(time.time()),
            "bundleCount": len(all_bundles),
            "assetCount": len(asset_to_bundles),
            "assetToBundles": asset_to_bundles,
            "catalogAssetToBundle": {},
            "scannedBundles": all_bundles,
        }
        _write_index_atomic(output_dir, index)
        msg = f"Checkpoint: {len(all_bundles)} bundles on disk."
        print(msg)
        return True, msg
    except Exception:
        import traceback
        error_msg = traceback.format_exc()
        print(f"Error checkpointing scan: {error_msg}")
        return False, error_msg


def finalize_scan(output_dir, progress_callback=None):
    """Step 3：合并缓存与新扫结果，建索引落盘。返回 (成功, 消息)。

    partial 结果也合法（用户中途停止扫描）。catalogAssetToBundle 不落盘，
    加载时从最新 catalog 重算（见 _apply_catalog_disambiguation）。
    """
    with _scan_write_lock:
        return _finalize_scan_locked(output_dir, progress_callback)


def _finalize_scan_locked(output_dir, progress_callback):
    global _scan_state
    report = (lambda m: (progress_callback and progress_callback(m), print(m)))

    snapshot = _snapshot_scan_state()
    if snapshot is None:
        return False, "No scan in progress. Call check_scan_needed first."

    state, cached, scanned = snapshot
    try:
        all_bundles = _completed_bundles(cached, scanned, state["all_bundle_hashes"])
        cached_count = len(cached)
        scanned_count = len(scanned)
        failed_count = sum(1 for i in scanned.values() if "error" in i)

        # 资产名 → bundle 列表（扫描索引，同名资产可能出现在多个 bundle）
        asset_to_bundles = {}
        for bundle_name, info in all_bundles.items():
            for asset_name in info.get("assets", []):
                bundles = asset_to_bundles.setdefault(asset_name, [])
                if bundle_name not in bundles:
                    bundles.append(bundle_name)

        os.makedirs(output_dir, exist_ok=True)
        index = {
            "schemaVersion": INDEX_SCHEMA_VERSION,
            "scannedAt": int(time.time()),
            "bundleCount": len(all_bundles),
            "assetCount": len(asset_to_bundles),
            "assetToBundles": asset_to_bundles,
            "catalogAssetToBundle": {},
            "scannedBundles": all_bundles,
        }

        ambiguous, resolved = _apply_catalog_disambiguation(index, output_dir)
        report(f"Catalog disambiguation: {ambiguous} ambiguous assets, {resolved} resolved")

        _write_index_atomic(output_dir, index)

        msg = (f"Index saved: {len(all_bundles)} bundles, {len(asset_to_bundles)} assets "
               f"(cached: {cached_count}, scanned: {scanned_count}, failed: {failed_count})")
        report(msg)
        return True, msg
    except Exception:
        import traceback
        error_msg = traceback.format_exc()
        report(f"Error finalizing scan: {error_msg}")
        return False, error_msg
    finally:
        with _scan_state_lock:
            if _scan_state is state:
                _scan_state = None


# ---------------------------------------------------------------------------
# 索引加载（resolver 用）
# ---------------------------------------------------------------------------

# 内存缓存：这个 JSON 很大，别每次 resolve 都重读重解
_index_cache = None
_index_cache_mtime = 0
_catalog_cache_mtime = 0


def load_local_index(output_dir):
    """加载本地索引（带内存缓存）。

    catalogAssetToBundle 总是从盘上最新 catalog 重算，保证扫描时没有
    catalog 的场合也能正确消解。索引或 catalog 的 mtime 变了缓存失效。
    没有有效缓存返回 None。
    """
    global _index_cache, _index_cache_mtime, _catalog_cache_mtime

    cache_path = os.path.join(output_dir, "local_bundle_index.json")
    try:
        current_mtime = os.path.getmtime(cache_path)
    except OSError:
        return None

    current_catalog_mtime = _get_latest_catalog_mtime(output_dir)
    if (_index_cache is not None
            and current_mtime == _index_cache_mtime
            and current_catalog_mtime == _catalog_cache_mtime):
        return _index_cache

    data = _load_existing_cache(cache_path)
    if data is not None:
        _apply_catalog_disambiguation(data, output_dir)
        _index_cache = data
        _index_cache_mtime = current_mtime
        _catalog_cache_mtime = current_catalog_mtime
    return data
