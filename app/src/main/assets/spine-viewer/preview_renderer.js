'use strict';

(() => {
    const element = id => document.getElementById(id);
    const scene = element('scene');
    const status = element('status');
    const params = new URLSearchParams(window.location.search);
    const theme = params.get('theme') === 'light' ? 'light' : 'dark';
    document.documentElement.dataset.theme = theme;

    function fileUrl(path) {
        if (!path || !path.startsWith('/') || path.split('/').some(part => part === '..')) {
            throw new Error('Expected a local file path.');
        }
        return 'file://' + path.split('/').map(encodeURIComponent).join('/');
    }

    function runtimeUrl(path, webgl42) {
        const name = webgl42 ? /\/spine-runtime\/spine-webgl-[\d.]+\.min\.js$/
            : /\/spine-runtime\/pixi-spine-[\d.]+\.js$/;
        if (!path || !name.test(path)) throw new Error('Missing local Spine runtime.');
        return fileUrl(path);
    }

    function requestFile(url, type) {
        return new Promise((resolve, reject) => {
            const request = new XMLHttpRequest();
            const fail = () => reject(new Error('Cannot read local asset: ' + url));
            request.open('GET', url);
            request.responseType = type;
            request.timeout = 15000;
            request.onerror = request.ontimeout = fail;
            request.onload = () => {
                if ((request.status === 0 || request.status === 200) && request.response !== null) {
                    resolve(request.response);
                } else fail();
            };
            request.send();
        });
    }

    function loadScript(url) {
        return new Promise((resolve, reject) => {
            const script = document.createElement('script');
            script.src = url;
            script.onload = resolve;
            script.onerror = () => reject(new Error('Cannot load the Spine runtime. Clear it and retry.'));
            document.head.appendChild(script);
        });
    }

    function binaryVersion(bytes) {
        // Spine 4.x begins with an eight-byte hash and a varint-length UTF-8 version.
        let pos = 8;
        let length = 0;
        for (let shift = 0; shift <= 28 && pos < bytes.length; shift += 7) {
            const byte = bytes[pos++];
            length += (byte & 127) * Math.pow(2, shift);
            if (byte < 128) {
                if (length <= 1 || length > 64 || pos + length - 1 > bytes.length) return '';
                return String.fromCharCode(...bytes.subarray(pos, pos + length - 1));
            }
        }
        return '';
    }

    function atlasPages(text) {
        const pages = new Map();
        let header = null;
        let afterBlank = true;
        for (const raw of text.split(/\r?\n/)) {
            const line = raw.trim();
            if (!line) {
                afterBlank = true;
                header = null;
            } else if (afterBlank && !line.includes(':')) {
                if (pages.has(line)) throw new Error('Duplicate atlas page: ' + line);
                header = { pma: false };
                pages.set(line, header);
                afterBlank = false;
            } else if (header) {
                if (!line.includes(':')) header = null; // First region, not a page property.
                else if (/^pma:\s*true\s*$/i.test(line)) header.pma = true;
            }
        }
        if (!pages.size) throw new Error('No texture pages found in the atlas.');
        return pages;
    }

    async function loadPage(atlasDir, name, reader) {
        const parts = name.replace(/\\/g, '/').split('/');
        if (parts.some(part => !part || part === '.' || part === '..' || part.includes(':'))) {
            throw new Error('Invalid texture path in atlas: ' + name);
        }
        const relative = parts.join('/');
        const basename = parts[parts.length - 1];
        // Bundle extraction flattens Unity texture names and writes a lowercase .png suffix.
        const candidates = new Set([relative, basename, basename.replace(/\.png$/i, '.png')]);
        let lastError;
        for (const path of candidates) {
            try {
                return await reader(fileUrl(atlasDir + '/' + path));
            } catch (error) {
                lastError = error;
            }
        }
        throw lastError;
    }

    function readImage(url) {
        return new Promise((resolve, reject) => {
            const image = new Image();
            image.onload = () => resolve(image);
            image.onerror = () => reject(new Error('Cannot load texture: ' + url));
            image.src = url;
        });
    }

    const zoom = element('zoom');
    const speed = element('speed');
    const mix = element('default-mix');
    const color = element('colorInput');
    const pma = element('pma');
    const camera = { zoom: 1, x: 0, y: 0 };
    color.value = theme === 'light' ? '#f7f5fa' : '#1a1a1a';

    function controls(viewer) {
        const updateZoom = value => {
            camera.zoom = Math.max(0.1, Math.min(5, value));
            zoom.value = Math.round(camera.zoom * 100);
            element('zoom-show').textContent = zoom.value + '%';
        };
        const updateSpeed = () => {
            viewer.setSpeed(Number(speed.value));
            element('speed-show').textContent = Number(speed.value).toFixed(2) + 'x';
        };
        let previousSpeed = 1;
        zoom.addEventListener('input', () => updateZoom(Number(zoom.value) / 100));
        speed.addEventListener('input', updateSpeed);
        mix.addEventListener('input', () => {
            viewer.state.data.defaultMix = Number(mix.value);
            element('default-mix-show').textContent = Number(mix.value).toFixed(1) + 's';
        });
        color.addEventListener('input', () => { scene.style.backgroundColor = color.value; });
        pma.addEventListener('change', () => viewer.setAlpha(pma.value));
        element('reset-zoom').addEventListener('click', () => updateZoom(1));
        element('reset-position').addEventListener('click', () => { camera.x = camera.y = 0; });
        element('pause-animation').addEventListener('click', () => {
            if (Number(speed.value)) {
                previousSpeed = Number(speed.value);
                speed.value = 0;
            } else speed.value = previousSpeed;
            updateSpeed();
        });

        const pointers = new Map();
        const canvas = viewer.canvas;
        const clampZoomAt = (factor, x, y, dx = 0, dy = 0) => {
            const oldZoom = camera.zoom;
            updateZoom(camera.zoom * factor);
            const ratio = camera.zoom / oldZoom;
            const rect = canvas.getBoundingClientRect();
            const ax = x - rect.left - rect.width / 2;
            const ay = y - rect.top - rect.height / 2;
            camera.x = ax + (camera.x - ax) * ratio + dx;
            camera.y = ay + (camera.y - ay) * ratio + dy;
        };
        canvas.addEventListener('pointerdown', event => {
            if (pointers.size === 2) return;
            pointers.set(event.pointerId, event);
            canvas.setPointerCapture(event.pointerId);
        });
        for (const name of ['pointerup', 'pointercancel', 'lostpointercapture']) {
            canvas.addEventListener(name, event => pointers.delete(event.pointerId));
        }
        canvas.addEventListener('pointermove', event => {
            const before = pointers.get(event.pointerId);
            if (!before) return;
            const dx = event.clientX - before.clientX;
            const dy = event.clientY - before.clientY;
            if (pointers.size === 1) {
                camera.x += dx;
                camera.y += dy;
            } else {
                const other = Array.from(pointers.values()).find(p => p !== before);
                const oldDistance = Math.hypot(before.clientX - other.clientX, before.clientY - other.clientY);
                const distance = Math.hypot(event.clientX - other.clientX, event.clientY - other.clientY);
                if (oldDistance > 1) clampZoomAt(distance / oldDistance,
                    (before.clientX + other.clientX) / 2, (before.clientY + other.clientY) / 2, dx / 2, dy / 2);
            }
            pointers.set(event.pointerId, event);
        });
        canvas.addEventListener('wheel', event => {
            event.preventDefault();
            clampZoomAt(Math.exp(-event.deltaY * 0.002), event.clientX, event.clientY);
        }, { passive: false });

        const data = viewer.data;
        const setSkin = name => {
            viewer.skeleton.setSkinByName(name);
            viewer.skeleton.setSlotsToSetupPose();
        };
        const play = name => viewer.state.setAnimation(0, name, true);
        const defaultSkin = data.defaultSkin || data.skins[0];
        if (defaultSkin) setSkin(defaultSkin.name);
        addOptions(element('skins'), 'skin', data.skins, setSkin, defaultSkin);
        if (data.animations.length) play(data.animations[0].name);
        addOptions(element('animations'), 'animation', data.animations, play, data.animations[0]);
    }

    function addOptions(list, group, items, onSelect, selected) {
        list.textContent = '';
        items.forEach((item, i) => {
            const li = document.createElement('li');
            const input = document.createElement('input');
            input.type = 'radio';
            input.id = group + '-' + i;
            input.name = group;
            input.checked = item === selected;
            input.addEventListener('change', () => onSelect(item.name));
            const label = document.createElement('label');
            label.htmlFor = input.id;
            label.textContent = item.name;
            if (typeof item.duration === 'number') {
                const duration = document.createElement('span');
                duration.textContent = item.duration.toFixed(3) + 's';
                label.appendChild(duration);
            }
            li.append(input, label);
            list.appendChild(li);
        });
    }

    function fit(width, height, boundsWidth, boundsHeight) {
        return Math.min(1, (width * 0.9) / Math.max(1, boundsWidth), (height * 0.9) / Math.max(1, boundsHeight));
    }

    async function pixiViewer(model, json, atlasText, atlasDir, pages) {
        const pixi = window.PIXI;
        if (!pixi || !pixi.spine) throw new Error('The Pixi Spine runtime is incomplete.');
        const { ALPHA_MODES, spine } = pixi;
        const textures = new Map();
        const atlas = await new Promise((resolve, reject) => {
            new spine.TextureAtlas(atlasText, (name, callback) => {
                loadPage(atlasDir, name, readImage).then(image => {
                    const mode = pages.get(name).pma ? ALPHA_MODES.PMA : ALPHA_MODES.UNPACK;
                    const texture = pixi.BaseTexture.from(image, { alphaMode: mode });
                    textures.set(name, texture);
                    callback(texture);
                }).catch(reject);
            }, resolve);
        });
        const spineParser = new spine.SpineParser();
        const parser = json ? spineParser.createJsonParser() : spineParser.createBinaryParser();
        const data = parser.readSkeletonData(atlas, model);
        const actor = new spine.Spine(data);
        actor.update(0);
        const bounds = actor.getLocalBounds();
        const app = new pixi.Application({
            antialias: true, autoDensity: true, backgroundAlpha: 0,
            resolution: Math.min(2, window.devicePixelRatio || 1),
        });
        scene.appendChild(app.view);
        app.stage.addChild(actor);
        actor.pivot.set(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
        app.ticker.add(() => {
            const width = Math.max(1, scene.clientWidth);
            const height = Math.max(1, scene.clientHeight);
            if (app.screen.width !== width || app.screen.height !== height) app.renderer.resize(width, height);
            actor.position.set(width / 2 + camera.x, height / 2 + camera.y);
            actor.scale.set(fit(width, height, bounds.width, bounds.height) * camera.zoom);
        });
        return {
            canvas: app.view, data, skeleton: actor.skeleton, state: actor.state,
            setSpeed(value) { actor.state.timeScale = value; },
            setAlpha(mode) {
                textures.forEach((texture, name) => {
                    const usePma = mode === 'auto' ? pages.get(name).pma : mode === 'on';
                    texture.alphaMode = usePma ? ALPHA_MODES.PMA : ALPHA_MODES.UNPACK;
                    texture.update();
                });
            },
        };
    }

    async function webglViewer(model, json, atlasText, atlasDir, pages) {
        const spine = window.spine;
        if (!spine || !spine.SceneRenderer) throw new Error('The Spine 4.2 WebGL runtime is incomplete.');
        const canvas = document.createElement('canvas');
        scene.appendChild(canvas);
        const context = new spine.ManagedWebGLRenderingContext(canvas, { alpha: false, antialias: true });
        const gl = context.gl;
        const renderer = new spine.SceneRenderer(canvas, context);
        const atlas = new spine.TextureAtlas(atlasText);
        const hasPma = Array.from(pages.values()).some(page => page.pma);
        for (const page of atlas.pages) {
            // The renderer takes one blend mode. Normalize straight pages only when a
            // mixed atlas needs PMA blending; never multiply an already-PMA page twice.
            const multiply = hasPma && !pages.get(page.name).pma;
            const image = typeof createImageBitmap === 'function'
                ? await loadPage(atlasDir, page.name, async url => createImageBitmap(await requestFile(url, 'blob'), {
                    premultiplyAlpha: multiply ? 'premultiply' : 'none',
                }))
                : await loadPage(atlasDir, page.name, readImage);
            gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, multiply);
            page.setTexture(new spine.GLTexture(context, image));
        }
        if (!atlas.pages.length) throw new Error('No texture pages found in the atlas.');
        gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
        const loader = new spine.AtlasAttachmentLoader(atlas);
        const parser = json ? new spine.SkeletonJson(loader) : new spine.SkeletonBinary(loader);
        const data = parser.readSkeletonData(model);
        const skeleton = new spine.Skeleton(data);
        const state = new spine.AnimationState(new spine.AnimationStateData(data));
        skeleton.updateWorldTransform(spine.Physics.reset);
        const offset = new spine.Vector2();
        const size = new spine.Vector2();
        skeleton.getBounds(offset, size, []);
        const hasBounds = Number.isFinite(offset.x) && Number.isFinite(offset.y) && size.x > 0 && size.y > 0;
        const centerX = hasBounds ? offset.x + size.x / 2 : 0;
        const centerY = hasBounds ? offset.y + size.y / 2 : 0;
        let usePma = hasPma;
        let rate = 1;
        let last = 0;

        function draw(now) {
            const delta = last ? Math.min(0.05, (now - last) / 1000) * rate : 0;
            last = now;
            const width = canvas.clientWidth;
            const height = canvas.clientHeight;
            if (width && height && !gl.isContextLost()) {
                skeleton.update(delta);
                state.update(delta);
                state.apply(skeleton);
                skeleton.updateWorldTransform(delta ? spine.Physics.update : spine.Physics.pose);
                renderer.resize(spine.ResizeMode.Expand);
                const cam = renderer.camera;
                const useScale = fit(width, height, hasBounds ? size.x : data.width || 1,
                    hasBounds ? size.y : data.height || 1) * camera.zoom;
                const unitsPerPixel = cam.viewportWidth / width;
                cam.zoom = unitsPerPixel / useScale;
                cam.position.set(centerX - camera.x / useScale, centerY + camera.y / useScale, 0);
                cam.update();
                const bg = parseInt(color.value.slice(1), 16);
                gl.clearColor((bg >> 16) / 255, ((bg >> 8) & 255) / 255, (bg & 255) / 255, 1);
                gl.clear(gl.COLOR_BUFFER_BIT);
                renderer.begin();
                renderer.drawSkeleton(skeleton, usePma);
                renderer.end();
            }
            requestAnimationFrame(renderFrame);
        }
        function renderFrame(now) {
            try { draw(now); } catch (error) { fail(error); }
        }
        requestAnimationFrame(renderFrame);
        return {
            canvas, data, skeleton, state,
            setSpeed(value) { rate = value; },
            setAlpha(mode) { usePma = mode === 'auto' ? hasPma : mode === 'on'; },
        };
    }

    function fail(error) {
        status.hidden = false;
        status.textContent = 'Spine preview could not start.\n' + error.message;
        console.error(error);
    }

    async function start() {
        const panel = element('main');
        const toggle = element('toggle-button');
        const syncPanel = () => {
            const collapsed = panel.classList.contains('side-collapsed');
            toggle.textContent = collapsed ? '\u2039' : '\u203a';
            toggle.setAttribute('aria-expanded', String(!collapsed));
        };
        toggle.addEventListener('click', () => { panel.classList.toggle('side-collapsed'); syncPanel(); });
        syncPanel();

        // URLSearchParams already decoded the query. Encode each literal path segment exactly once.
        const skel = params.get('skel');
        const atlas = params.get('atlas');
        const json = /\.json$/i.test(skel);
        const [raw, atlasRaw] = await Promise.all([
            requestFile(fileUrl(skel), json ? 'text' : 'arraybuffer'),
            requestFile(fileUrl(atlas), 'text'),
        ]);
        const model = json ? JSON.parse(raw.replace(/^\uFEFF/, '')) : new Uint8Array(raw);
        const version = json ? model && model.skeleton && model.skeleton.spine : binaryVersion(model);
        if (json && typeof version !== 'string') throw new Error('Not a Spine skeleton JSON.');
        const use42 = /^4\.2(?:\.|$)/.test(version);
        if (!use42) await loadScript('./js/pixi.min.js');
        await loadScript(runtimeUrl(params.get(use42 ? 'runtime42' : 'runtime'), use42));
        const atlasText = atlasRaw.replace(/^\uFEFF/, '');
        const pages = atlasPages(atlasText);
        const atlasDir = atlas.slice(0, atlas.lastIndexOf('/'));
        const createViewer = use42 ? webglViewer : pixiViewer;
        controls(await createViewer(model, json, atlasText, atlasDir, pages));
        status.hidden = true;
    }

    start().catch(fail);
})();
