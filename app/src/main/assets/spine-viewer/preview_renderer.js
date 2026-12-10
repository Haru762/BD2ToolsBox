'use strict';

(() => {
    const element = id => document.getElementById(id);
    const scene = element('scene');
    const status = element('status');
    const params = new URLSearchParams(window.location.search);
    const theme = params.get('theme') === 'light' ? 'light' : 'dark';
    const isEn = params.get('lang') === 'en';
    document.documentElement.dataset.theme = theme;

    function applyStaticI18n() {
        if (!isEn) return;
        document.documentElement.lang = 'en';
        document.title = 'Spine Preview';
        const quickBar = element('quick-bar');
        if (quickBar) quickBar.setAttribute('aria-label', 'Quick actions');
        const setText = (id, text) => {
            const el = element(id);
            if (el) el.textContent = text;
        };
        setText('close-preview', 'Back');
        setText('framing-mode', 'View: Subject');
        setText('rotate-screen', 'Rotate');
        setText('status', 'Loading Spine preview…');
        const toggle = element('toggle-button');
        if (toggle) toggle.setAttribute('aria-label', 'Toggle control panel');

        const titles = document.querySelectorAll('.control-group-title');
        const enTitles = ['Camera & Speed', 'Display & Controls', 'Skins', 'Animations'];
        titles.forEach((node, idx) => {
            if (enTitles[idx]) node.textContent = enTitles[idx];
        });
        const labelMap = {
            'zoom': 'Zoom',
            'speed': 'Speed',
            'default-mix': 'Mix Transition',
            'colorInput': 'Background',
            'pma': 'Premultiplied Alpha',
        };
        Object.entries(labelMap).forEach(([forId, text]) => {
            const lbl = document.querySelector('label[for="' + forId + '"]');
            if (lbl) lbl.textContent = text;
        });
        const pmaSelect = element('pma');
        if (pmaSelect) {
            const optMap = { auto: 'Auto (Atlas Default)', on: 'On', off: 'Off' };
            Array.from(pmaSelect.options).forEach(opt => {
                if (optMap[opt.value]) opt.textContent = optMap[opt.value];
            });
        }
        setText('reset-position', 'Reset Pos');
        setText('pause-animation', 'Pause / Play');
        setText('reset-zoom', 'Reset Zoom');
    }
    applyStaticI18n();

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

    function atlasPage(pages, name) {
        return pages.get(name) ||
            Array.from(pages.entries()).find(([key]) => key.toLowerCase() === String(name).toLowerCase())?.[1] ||
            { pma: false };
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

    function computeFraming(skeleton, fallbackW, fallbackH) {
        const matteRe = /^(?:b_)?bg_black\d*$|^black\d*$|(?:^|[_ -])(?:letterbox|black_mask|curtain)\d*(?:$|[_ -])/i;
        const sceneryRe = /^(?:[bs]_)?bg(?:\d+|_|$)|^(?:sky|city|doro|tree|building|cloud|water|lamp|lamap|silhouette_bg|silhouette_light)(?:$|[_ \d(-])/i;
        const stripTag = s => String(s || '').replace(/_noneblack\d*$/i, '').trim();

        const all = [];
        const drawOrder = (skeleton && skeleton.drawOrder) || [];
        for (const slot of drawOrder) {
            if (!slot || (slot.bone && slot.bone.active === false)) continue;
            if (slot.color && slot.color.a <= 0.01) continue;
            const att = typeof slot.getAttachment === 'function' ? slot.getAttachment() : slot.attachment;
            if (!att || typeof att.computeWorldVertices !== 'function') continue;
            if ('endSlot' in att) continue;
            let v;
            try {
                if (typeof att.worldVerticesLength === 'number') {
                    v = new Float32Array(att.worldVerticesLength);
                    att.computeWorldVertices(slot, 0, v.length, v, 0, 2);
                } else {
                    v = new Float32Array(8);
                    // Spine 4.1 JSON region offsets can be zero until the first render.
                    if (att.offset && att.offset.length === 8 && att.offset.every(v => v === 0)) {
                        if (typeof att.updateOffset === 'function') {
                            try { att.updateOffset(); } catch (_) {}
                        } else if (typeof att.updateRegion === 'function') {
                            try { att.updateRegion(); } catch (_) {}
                        }
                    }
                    att.computeWorldVertices(slot, v, 0, 2);
                }
            } catch (_) {
                continue;
            }
            let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
            for (let i = 0; i < v.length; i += 2) {
                const x = v[i], y = v[i + 1];
                if (Number.isFinite(x) && Number.isFinite(y)) {
                    if (x < x0) x0 = x;
                    if (x > x1) x1 = x;
                    if (y < y0) y0 = y;
                    if (y > y1) y1 = y;
                }
            }
            if (!(x1 > x0 && y1 > y0)) continue;
            const slotClean = stripTag(slot.data && slot.data.name);
            const attClean = stripTag(att.name);
            all.push({
                slotClean, attClean, x0, y0, x1, y1,
                w: x1 - x0, h: y1 - y0,
                cx: (x0 + x1) / 2, cy: (y0 + y1) / 2,
            });
        }

        const union = list => {
            if (!list.length) {
                const w = Math.max(1, fallbackW || 1000);
                const h = Math.max(1, fallbackH || 1000);
                return { cx: 0, cy: 0, w, h };
            }
            let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
            for (const b of list) {
                if (b.x0 < x0) x0 = b.x0;
                if (b.x1 > x1) x1 = b.x1;
                if (b.y0 < y0) y0 = b.y0;
                if (b.y1 > y1) y1 = b.y1;
            }
            const rawW = Math.max(1, x1 - x0);
            const rawH = Math.max(1, y1 - y0);
            return { cx: (x0 + x1) / 2, cy: (y0 + y1) / 2, w: rawW * 1.06, h: rawH * 1.06 };
        };

        const nonMatte = all.filter(b => !matteRe.test(b.slotClean) && !matteRe.test(b.attClean));
        const onStage = nonMatte.filter(b =>
            Math.max(b.w, b.h) <= 5500 &&
            b.x1 >= -2600 && b.x0 <= 2600 && b.y1 >= -3400 && b.y0 <= 3400
        );
        const sceneList = onStage.length ? onStage : (nonMatte.length ? nonMatte : all);
        const scene = union(sceneList);

        const subjectCandidates = sceneList.filter(b =>
            !sceneryRe.test(b.slotClean) && !sceneryRe.test(b.attClean) &&
            !(b.w > 2800 && b.h > 2400)
        );
        const subject = subjectCandidates.length >= 5 ? union(subjectCandidates) : scene;
        return { subject, scene };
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
            camera.zoom = Math.max(0.1, Math.min(15, value));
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

        let framingMode = 'subject';
        const framingButton = element('framing-mode');
        const updateFramingLabel = () => {
            if (isEn) {
                framingButton.textContent = framingMode === 'subject' ? 'View: Subject' : 'View: Full Scene';
            } else {
                framingButton.textContent = framingMode === 'subject' ? '视角：角色' : '视角：全景';
            }
        };
        framingButton.addEventListener('click', () => {
            framingMode = framingMode === 'subject' ? 'scene' : 'subject';
            camera.x = camera.y = 0;
            updateZoom(1);
            updateFramingLabel();
            viewer.reframe(framingMode);
        });
        element('close-preview').addEventListener('click', () => {
            window.location.href = 'bd2preview://close';
        });
        element('rotate-screen').addEventListener('click', () => {
            window.location.href = 'bd2preview://rotate';
        });
        updateFramingLabel();

        const pointers = new Map();
        const tapStarts = new Map();
        let lastTap = null;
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
        const quickZoomAt = (x, y) => {
            const target = Math.abs(camera.zoom - 1) <= Math.abs(camera.zoom - 2.5) ? 2.5 : 1;
            clampZoomAt(target / camera.zoom, x, y);
        };
        canvas.addEventListener('pointerdown', event => {
            if (pointers.size === 2) return;
            if (pointers.size === 0) {
                tapStarts.set(event.pointerId, {
                    x: event.clientX, y: event.clientY, time: Date.now(),
                });
            } else {
                tapStarts.clear();
                lastTap = null;
            }
            pointers.set(event.pointerId, event);
            canvas.setPointerCapture(event.pointerId);
        });
        canvas.addEventListener('pointerup', event => {
            const start = tapStarts.get(event.pointerId);
            const now = Date.now();
            const isTap = start && pointers.size === 1 && now - start.time <= 280 &&
                Math.hypot(event.clientX - start.x, event.clientY - start.y) <= 28;
            if (isTap) {
                if (lastTap && now - lastTap.time <= 280 &&
                    Math.hypot(event.clientX - lastTap.x, event.clientY - lastTap.y) <= 28) {
                    quickZoomAt(event.clientX, event.clientY);
                    lastTap = null;
                } else {
                    lastTap = { x: event.clientX, y: event.clientY, time: now };
                }
            } else {
                lastTap = null;
            }
            tapStarts.delete(event.pointerId);
            pointers.delete(event.pointerId);
        });
        canvas.addEventListener('pointercancel', event => {
            tapStarts.delete(event.pointerId);
            pointers.delete(event.pointerId);
            lastTap = null;
        });
        canvas.addEventListener('lostpointercapture', event => {
            if (pointers.has(event.pointerId)) {
                tapStarts.delete(event.pointerId);
                pointers.delete(event.pointerId);
                lastTap = null;
            }
        });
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
        let activeSkin = (data.defaultSkin || data.skins[0])?.name || null;
        let activeAnim = data.animations[0]?.name || null;
        const applyActivePose = () => {
            viewer.applyPose(activeSkin, activeAnim);
            viewer.reframe(framingMode);
        };
        const setSkin = name => {
            activeSkin = name;
            applyActivePose();
        };
        const play = name => {
            activeAnim = name;
            applyActivePose();
        };
        const selectSkinAndSyncUi = name => {
            if (!name || !data.skins.some(skin => skin.name === name)) return;
            setSkin(name);
            const inputs = element('skins').querySelectorAll('input[name="skin"]');
            data.skins.forEach((skin, idx) => {
                if (inputs[idx]) inputs[idx].checked = skin.name === name;
            });
        };
        applyActivePose();
        addOptions(element('skins'), 'skin', data.skins, name => {
            setSkin(name);
            notifyNativeSkins(data.skins.map(s => s.name), name);
        }, data.skins.find(skin => skin.name === activeSkin));
        addOptions(element('animations'), 'animation', data.animations, play,
            data.animations.find(animation => animation.name === activeAnim));
        notifyNativeSkins(data.skins.map(s => s.name), activeSkin);
        window.addEventListener('hashchange', () => {
            const hashParams = new URLSearchParams(window.location.hash.replace(/^#/, ''));
            const requestedSkin = hashParams.get('skin');
            if (requestedSkin && requestedSkin !== activeSkin) {
                selectSkinAndSyncUi(requestedSkin);
                notifyNativeSkins(data.skins.map(s => s.name), activeSkin);
            }
        });
    }

    function notifyNativeSkins(skinNames, activeSkinName) {
        try {
            const link = document.createElement('a');
            const encodedList = encodeURIComponent(JSON.stringify(skinNames || []));
            const encodedActive = encodeURIComponent(activeSkinName || '');
            link.href = 'bd2preview://skins?list=' + encodedList + '&active=' + encodedActive;
            link.click();
        } catch (_) {}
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
        return Math.min(4, (width * 0.92) / Math.max(1, boundsWidth), (height * 0.92) / Math.max(1, boundsHeight));
    }

    async function pixiViewer(model, json, atlasText, atlasDir, pages) {
        const pixi = window.PIXI;
        if (!pixi || !pixi.spine) throw new Error('The Pixi Spine runtime is incomplete.');
        const { ALPHA_MODES, spine } = pixi;
        const textures = new Map();
        const atlas = await new Promise((resolve, reject) => {
            new spine.TextureAtlas(atlasText, (name, callback) => {
                loadPage(atlasDir, name, readImage).then(image => {
                    const mode = atlasPage(pages, name).pma ? ALPHA_MODES.PMA : ALPHA_MODES.UNPACK;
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
        const app = new pixi.Application({
            antialias: true, autoDensity: true, backgroundAlpha: 0,
            resolution: Math.min(2, window.devicePixelRatio || 1),
        });
        scene.appendChild(app.view);
        app.stage.addChild(actor);
        let frame = {
            cx: 0, cy: 0,
            w: Math.max(1, data.width || 1000),
            h: Math.max(1, data.height || 1000),
        };
        app.ticker.add(() => {
            const width = Math.max(1, scene.clientWidth);
            const height = Math.max(1, scene.clientHeight);
            if (app.screen.width !== width || app.screen.height !== height) app.renderer.resize(width, height);
            actor.position.set(width / 2 + camera.x, height / 2 + camera.y);
            actor.scale.set(fit(width, height, frame.w, frame.h) * camera.zoom);
        });
        const skeleton = actor.skeleton;
        const state = actor.state;
        return {
            canvas: app.view, data, skeleton, state,
            applyPose(skinName, animName) {
                resetSkeletonPose(skeleton);
                state.clearTracks();
                if (skinName) {
                    skeleton.setSkinByName(skinName);
                    skeleton.setSlotsToSetupPose();
                }
                if (animName) state.setAnimation(0, animName, true);
                actor.update(0);
            },
            reframe(mode) {
                const frames = computeFraming(skeleton, data.width, data.height);
                const selected = frames[mode] || frames.subject;
                if (selected && Number.isFinite(selected.cx) && Number.isFinite(selected.cy) &&
                    Number.isFinite(selected.w) && selected.w > 0 &&
                    Number.isFinite(selected.h) && selected.h > 0) {
                    frame = selected;
                } else {
                    const bounds = actor.getLocalBounds();
                    frame = {
                        cx: bounds.x + bounds.width / 2,
                        cy: bounds.y + bounds.height / 2,
                        w: Math.max(1, bounds.width),
                        h: Math.max(1, bounds.height),
                    };
                }
                actor.pivot.set(frame.cx, frame.cy);
            },
            setSpeed(value) { state.timeScale = value; },
            setAlpha(mode) {
                textures.forEach((texture, name) => {
                    const usePma = mode === 'auto' ? atlasPage(pages, name).pma : mode === 'on';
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
            const multiply = hasPma && !atlasPage(pages, page.name).pma;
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
        let centerX = 0;
        let centerY = 0;
        let boundsW = Math.max(1, data.width || 1000);
        let boundsH = Math.max(1, data.height || 1000);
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
                const useScale = fit(width, height, boundsW, boundsH) * camera.zoom;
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
            applyPose(skinName, animName) {
                resetSkeletonPose(skeleton);
                state.clearTracks();
                if (skinName) {
                    skeleton.setSkinByName(skinName);
                    skeleton.setSlotsToSetupPose();
                }
                if (animName) state.setAnimation(0, animName, true);
                state.update(0);
                state.apply(skeleton);
                skeleton.updateWorldTransform(spine.Physics.reset);
            },
            reframe(mode) {
                const frames = computeFraming(skeleton, data.width, data.height);
                const frame = frames[mode] || frames.subject;
                if (frame && Number.isFinite(frame.cx) && Number.isFinite(frame.cy) &&
                    Number.isFinite(frame.w) && frame.w > 0 &&
                    Number.isFinite(frame.h) && frame.h > 0) {
                    centerX = frame.cx;
                    centerY = frame.cy;
                    boundsW = frame.w;
                    boundsH = frame.h;
                }
            },
            setSpeed(value) { rate = value; },
            setAlpha(mode) { usePma = mode === 'auto' ? hasPma : mode === 'on'; },
        };
    }

    function resetSkeletonPose(skeleton) {
        if (typeof skeleton.setToSetupPose === 'function') {
            skeleton.setToSetupPose();
        } else {
            skeleton.setBonesToSetupPose();
            skeleton.setSlotsToSetupPose();
        }
    }

    function fail(error) {
        status.hidden = false;
        const prefix = isEn ? 'Spine preview could not start.\n' : '无法启动 Spine 预览：\n';
        status.textContent = prefix + error.message;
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
        if (!use42) {
            await loadScript('./js/pixi.min.js');
            await loadScript('./js/pixi-unsafe-eval.min.js');
        }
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
