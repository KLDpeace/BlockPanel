'use strict'
/**
 * BlockPanel 零依赖轻量级 3D 玩家视角与角色操控渲染器
 * - WebGL 1.0 + 32x32 开源原版风常见方块图集 (blocks_atlas.png)
 * - 支持 13 类常见生物/玩家/掉落物 3D 多部件立体模型
 * - 支持第一人称观战锁定、自由环视拖拽、以及操控自己时的实时转视角回调
 */
window.BlockPanelPov3D = (function () {
  const ATLAS_COLS = 8
  const ATLAS_ROWS = 8
  const WHITE_TILE = 23
  const FACE_STEVE = 44
  const FACE_ALEX = 45
  const FACE_ZOMBIE = 46
  const FACE_CREEPER = 47

  function tileFor (cat, dir) {
    switch (cat) {
      case 1: return dir === 0 ? 0 : dir === 1 ? 2 : 1 // 草方块
      case 2: return 2   // 泥土
      case 3: return 3   // 石头
      case 4: return 4   // 基岩
      case 5: return 5   // 水
      case 6: return 6   // 岩浆
      case 7: return 7   // 沙子
      case 8: return 8   // 沙砾
      case 9: return (dir === 0 || dir === 1) ? 10 : 9 // 原木
      case 10: return 11 // 树叶
      case 11: return 12 // 木板
      case 12: return 13 // 砖块
      case 13: return 14 // 玻璃
      case 14: return 15 // 铁矿
      case 15: return 16 // 黑曜石
      case 16: return 17 // 雪/冰
      case 17: return 18 // 羊毛/混凝土
      case 18: return 19 // 下界岩
      case 19: return 20 // 末地石
      case 20: return 21 // 箱子
      case 21: return 24 // 煤矿
      case 23: return 25 // 金矿
      case 24: return 26 // 钻石矿
      case 25: return 27 // 红石/绿宝石/青金石矿
      case 26: return 28 // 熔炉
      case 27: return 29 // 书架/工作台
      case 28: return 22 // 圆石
      case 29: return dir === 0 ? 61 : dir === 1 ? 30 : 63 // 活塞（木顶+铁箍木边侧+石底）
      case 30: return dir === 0 ? 62 : dir === 1 ? 30 : 63 // 粘性活塞（绿色粘液顶+活塞侧）
      case 31: return 60 // TNT
      case 32: return 30 // 石砖
      case 33: return 31 // 苔石
      case 34: return (dir === 0 || dir === 1) ? 10 : 32 // 白桦原木
      case 35: return 33 // 白桦木板
      case 36: return (dir === 0 || dir === 1) ? 10 : 34 // 云杉/深色橡木原木
      case 37: return 35 // 云杉/深色橡木板
      case 38: return 36 // 冰
      case 39: return 37 // 粘土
      case 40: return 38 // 红沙/红砂岩
      case 41: return 39 // 仙人掌
      case 42: return 40 // 钻石/绿宝石/青金石块
      case 43: return 41 // 金块/荧石/海绵
      case 44: return 42 // 铁块/石英块/铁砧
      case 45: return 43 // 下界砖
      case 48: case 49: case 50: case 51: case 52: case 53:
      case 54: case 55: case 56: case 57: case 58: case 59:
        return cat // 12 色羊毛/混凝土/陶瓦
      default: return 22
    }
  }

  function alphaFor (cat) {
    if (cat === 5) return 0.76
    if (cat === 13) return 0.65
    if (cat === 38) return 0.78
    return 1.0
  }

  const FACE_VERTS = [
    [[0, 1, 0], [0, 1, 1], [1, 1, 1], [1, 1, 0]],
    [[0, 0, 1], [0, 0, 0], [1, 0, 0], [1, 0, 1]],
    [[1, 0, 1], [1, 0, 0], [1, 1, 0], [1, 1, 1]],
    [[0, 0, 0], [0, 0, 1], [0, 1, 1], [0, 1, 0]],
    [[0, 0, 1], [1, 0, 1], [1, 1, 1], [0, 1, 1]],
    [[1, 0, 0], [0, 0, 0], [0, 1, 0], [1, 1, 0]]
  ]
  const FACE_SHADE = [1.0, 0.56, 0.78, 0.74, 0.88, 0.85]
  const QUAD_UV = [[0, 1], [1, 1], [1, 0], [0, 0]]

  const VS_SRC = `
    attribute vec3 aPos;
    attribute vec4 aCol;
    attribute vec2 aUv;
    uniform mat4 uMvp;
    varying vec4 vCol;
    varying vec2 vUv;
    varying float vDist;
    void main() {
      vec4 p = uMvp * vec4(aPos, 1.0);
      gl_Position = p;
      vCol = aCol;
      vUv = aUv;
      vDist = length(p.xyz);
    }
  `

  const FS_SRC = `
    precision mediump float;
    uniform sampler2D uTex;
    uniform vec3 uSky;
    uniform vec2 uFog;
    varying vec4 vCol;
    varying vec2 vUv;
    varying float vDist;
    void main() {
      vec4 tex = texture2D(uTex, vUv);
      float a = tex.a * vCol.a;
      if (a < 0.08) discard;
      vec3 base = tex.rgb * vCol.rgb;
      float fog = clamp((vDist - uFog.x) / uFog.y, 0.0, 0.88);
      vec3 col = mix(base, uSky, fog);
      gl_FragColor = vec4(col, a);
    }
  `

  function compile (gl, type, src) {
    const sh = gl.createShader(type)
    gl.shaderSource(sh, src)
    gl.compileShader(sh)
    return sh
  }

  function mat4Perspective (fovRad, aspect, near, far) {
    const f = 1.0 / Math.tan(fovRad / 2)
    const nf = 1 / (near - far)
    return new Float32Array([
      f / aspect, 0, 0, 0,
      0, f, 0, 0,
      0, 0, (far + near) * nf, -1,
      0, 0, (2 * far * near) * nf, 0
    ])
  }

  function mat4LookAt (ex, ey, ez, cx, cy, cz) {
    let zx = ex - cx, zy = ey - cy, zz = ez - cz
    let zl = Math.hypot(zx, zy, zz) || 1
    zx /= zl; zy /= zl; zz /= zl
    let xx = zz, xy = 0, xz = -zx
    let xl = Math.hypot(xx, xy, xz) || 1
    xx /= xl; xy /= xl; xz /= xl
    const yx = zy * xz - zz * xy
    const yy = zz * xx - zx * xz
    const yz = zx * xy - zy * xx
    return new Float32Array([
      xx, yx, zx, 0,
      xy, yy, zy, 0,
      xz, yz, zz, 0,
      -(xx * ex + xy * ey + xz * ez),
      -(yx * ex + yy * ey + yz * ez),
      -(zx * ex + zy * ey + zz * ez),
      1
    ])
  }

  function mat4Mul (a, b) {
    const out = new Float32Array(16)
    for (let c = 0; c < 4; c++) {
      for (let r = 0; r < 4; r++) {
        out[c * 4 + r] =
          a[0 * 4 + r] * b[c * 4 + 0] +
          a[1 * 4 + r] * b[c * 4 + 1] +
          a[2 * 4 + r] * b[c * 4 + 2] +
          a[3 * 4 + r] * b[c * 4 + 3]
      }
    }
    return out
  }

  function decodeB64 (b64) {
    if (!b64) return new Uint8Array(0)
    const bin = atob(b64)
    const arr = new Uint8Array(bin.length)
    for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i)
    return arr
  }

  function skyForTime (slot) {
    if (slot === 'midnight') return [0.10, 0.13, 0.22]
    if (slot === 'sunset') return [0.85, 0.59, 0.44]
    return [0.58, 0.76, 0.94]
  }

  function tileUvBounds (tileIdx) {
    const col = tileIdx % ATLAS_COLS
    const row = Math.floor(tileIdx / ATLAS_COLS)
    const epsU = 0.0012
    const epsV = 0.0024
    return [
      col / ATLAS_COLS + epsU,
      row / ATLAS_ROWS + epsV,
      (col + 1) / ATLAS_COLS - epsU,
      (row + 1) / ATLAS_ROWS - epsV
    ]
  }

  function create (canvas, opts) {
    const nativeMode = !!(opts && opts.nativeMode)
    const onLookDelta = opts && opts.onLookDelta ? opts.onLookDelta : null
    const onFreeLookDelta = opts && opts.onFreeLookDelta ? opts.onFreeLookDelta : null
    const onTapUse = opts && opts.onTapUse ? opts.onTapUse : null
    const onHoldAttack = opts && opts.onHoldAttack ? opts.onHoldAttack : null

    // 原生 OpenGL ES 2.0 模式：不创建 WebGL 上下文，仅接管零延迟触控/射线/滑屏转视角
    if (nativeMode) {
      let cam = { x: 0, y: 64, z: 0, yaw: 0, pitch: 0 }
      let freeLook = false
      let controlSelf = false
      let dragActive = false
      let startX = 0, startY = 0, lastX = 0, lastY = 0
      let startTs = 0, movedDist = 0
      let holdTimer = 0, holdLoop = 0, isHoldingAttack = false

      const screenToRay = (clientX, clientY) => {
        const rect = canvas.getBoundingClientRect()
        const w = Math.max(1, rect.width)
        const h = Math.max(1, rect.height)
        const ndcX = ((clientX - rect.left) / w) * 2 - 1
        const ndcY = 1 - ((clientY - rect.top) / h) * 2
        const yawRad = cam.yaw * Math.PI / 180
        const pitchRad = cam.pitch * Math.PI / 180
        const fx = -Math.sin(yawRad) * Math.cos(pitchRad)
        const fy = -Math.sin(pitchRad)
        const fz = Math.cos(yawRad) * Math.cos(pitchRad)
        const zx = -fx, zy = -fy, zz = -fz
        let rx = zz, ry = 0, rz = -zx
        const rl = Math.hypot(rx, ry, rz) || 1
        rx /= rl; ry /= rl; rz /= rl
        const ux = zy * rz - zz * ry
        const uy = zz * rx - zx * rz
        const uz = zx * ry - zy * rx
        const tanHalf = Math.tan(70 * Math.PI / 360)
        const sx = ndcX * (w / h) * tanHalf
        const sy = ndcY * tanHalf
        let dx = fx + rx * sx + ux * sy
        let dy = fy + ry * sx + uy * sy
        let dz = fz + rz * sx + uz * sy
        const dl = Math.hypot(dx, dy, dz) || 1
        return { rx: dx / dl, ry: dy / dl, rz: dz / dl, x: clientX - rect.left, y: clientY - rect.top }
      }

      const clearHoldTimers = () => {
        if (holdTimer) { clearTimeout(holdTimer); holdTimer = 0 }
        if (holdLoop) { clearInterval(holdLoop); holdLoop = 0 }
        if (isHoldingAttack) {
          isHoldingAttack = false
          if (onHoldAttack) onHoldAttack(0, null)
        }
      }

      canvas.addEventListener('pointerdown', (e) => {
        if (!freeLook && !controlSelf) return
        dragActive = true
        startX = lastX = e.clientX
        startY = lastY = e.clientY
        startTs = Date.now()
        movedDist = 0
        try { canvas.setPointerCapture(e.pointerId) } catch {}
        if (controlSelf && !freeLook && onHoldAttack) {
          clearHoldTimers()
          holdTimer = setTimeout(() => {
            if (dragActive && movedDist < 14) {
              isHoldingAttack = true
              onHoldAttack(1, screenToRay(lastX, lastY))
              holdLoop = setInterval(() => {
                if (dragActive && isHoldingAttack) onHoldAttack(2, screenToRay(lastX, lastY))
              }, 200)
            }
          }, 240)
        }
      })
      canvas.addEventListener('pointermove', (e) => {
        if (!dragActive) return
        const dx = e.clientX - lastX
        const dy = e.clientY - lastY
        lastX = e.clientX
        lastY = e.clientY
        movedDist = Math.hypot(e.clientX - startX, e.clientY - startY)
        if (movedDist >= 14 && !isHoldingAttack && holdTimer) {
          clearTimeout(holdTimer)
          holdTimer = 0
        }
        if (freeLook && onFreeLookDelta) {
          onFreeLookDelta(dx * 0.42, dy * 0.35)
        } else if (controlSelf && onLookDelta && !isHoldingAttack) {
          onLookDelta(dx * 0.38, dy * 0.30)
        }
      })
      const endDrag = () => {
        const elapsed = Date.now() - startTs
        const wasTap = dragActive && controlSelf && !freeLook && !isHoldingAttack && movedDist < 12 && elapsed < 240
        const tapRay = wasTap ? screenToRay(startX, startY) : null
        dragActive = false
        clearHoldTimers()
        if (wasTap && tapRay && onTapUse) onTapUse(tapRay)
      }
      canvas.addEventListener('pointerup', endDrag)
      canvas.addEventListener('pointercancel', endDrag)

      return {
        start () {},
        stop () { clearHoldTimers() },
        setFreeLook (on) { freeLook = !!on },
        setControlSelf (on) { controlSelf = !!on },
        update (snap) {
          if (!snap) return
          cam = { x: snap.x || 0, y: snap.y || 64, z: snap.z || 0, yaw: snap.yaw || 0, pitch: snap.pitch || 0 }
        }
      }
    }

    const gl = canvas.getContext('webgl', { antialias: false, alpha: false, depth: true })
    if (!gl) return null

    const prog = gl.createProgram()
    gl.attachShader(prog, compile(gl, gl.VERTEX_SHADER, VS_SRC))
    gl.attachShader(prog, compile(gl, gl.FRAGMENT_SHADER, FS_SRC))
    gl.linkProgram(prog)
    gl.useProgram(prog)

    const locPos = gl.getAttribLocation(prog, 'aPos')
    const locCol = gl.getAttribLocation(prog, 'aCol')
    const locUv = gl.getAttribLocation(prog, 'aUv')
    const locMvp = gl.getUniformLocation(prog, 'uMvp')
    const locSky = gl.getUniformLocation(prog, 'uSky')
    const locFog = gl.getUniformLocation(prog, 'uFog')
    const locTex = gl.getUniformLocation(prog, 'uTex')

    const atlasTex = gl.createTexture()
    gl.bindTexture(gl.TEXTURE_2D, atlasTex)
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array([220, 220, 220, 255]))
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE)

    const atlasImg = new Image()
    atlasImg.onload = () => {
      gl.bindTexture(gl.TEXTURE_2D, atlasTex)
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, 0)
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, atlasImg)
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST)
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST)
    }
    atlasImg.src = 'blocks_atlas.png'

    const vbo = gl.createBuffer()
    const transVbo = gl.createBuffer()
    const entVbo = gl.createBuffer()

    let worldVertCount = 0
    let transVertCount = 0
    let entVertCount = 0
    let origin = { x: 0, y: 64, z: 0 }
    let cam = { x: 0, y: 64, z: 0, yaw: 0, pitch: 0 }
    let freeLook = false
    let controlSelf = false
    let freeYaw = 0
    let freePitch = 15
    let sky = [0.58, 0.76, 0.94]
    let maxChunks = 4
    let rafId = 0
    let running = false

    function screenToRay (clientX, clientY) {
      const rect = canvas.getBoundingClientRect()
      const w = Math.max(1, rect.width)
      const h = Math.max(1, rect.height)
      const ndcX = ((clientX - rect.left) / w) * 2 - 1
      const ndcY = 1 - ((clientY - rect.top) / h) * 2
      const yawRad = cam.yaw * Math.PI / 180
      const pitchRad = cam.pitch * Math.PI / 180
      const fx = -Math.sin(yawRad) * Math.cos(pitchRad)
      const fy = -Math.sin(pitchRad)
      const fz = Math.cos(yawRad) * Math.cos(pitchRad)
      // 相机后向 z = -forward，右向 right = normalize(cross((0,1,0), z))
      const zx = -fx, zy = -fy, zz = -fz
      let rx = zz, ry = 0, rz = -zx
      const rl = Math.hypot(rx, ry, rz) || 1
      rx /= rl; ry /= rl; rz /= rl
      const ux = zy * rz - zz * ry
      const uy = zz * rx - zx * rz
      const uz = zx * ry - zy * rx

      const tanHalf = Math.tan(70 * Math.PI / 360)
      const sx = ndcX * (w / h) * tanHalf
      const sy = ndcY * tanHalf
      let dx = fx + rx * sx + ux * sy
      let dy = fy + ry * sx + uy * sy
      let dz = fz + rz * sx + uz * sy
      const dl = Math.hypot(dx, dy, dz) || 1
      return {
        rx: dx / dl,
        ry: dy / dl,
        rz: dz / dl,
        x: clientX - rect.left,
        y: clientY - rect.top
      }
    }

    let dragActive = false
    let startX = 0, startY = 0, lastX = 0, lastY = 0
    let startTs = 0, movedDist = 0
    let holdTimer = 0, holdLoop = 0, isHoldingAttack = false

    const clearHoldTimers = () => {
      if (holdTimer) { clearTimeout(holdTimer); holdTimer = 0 }
      if (holdLoop) { clearInterval(holdLoop); holdLoop = 0 }
      if (isHoldingAttack) {
        isHoldingAttack = false
        if (onHoldAttack) onHoldAttack(0, null)
      }
    }

    canvas.addEventListener('pointerdown', (e) => {
      if (!freeLook && !controlSelf) return
      dragActive = true
      startX = lastX = e.clientX
      startY = lastY = e.clientY
      startTs = Date.now()
      movedDist = 0
      try { canvas.setPointerCapture(e.pointerId) } catch {}
      // 基岩版长按屏幕任意位置：超过 240ms 未明显移动 -> 对手指指向的位置挖掘/攻击
      if (controlSelf && !freeLook && onHoldAttack) {
        clearHoldTimers()
        holdTimer = setTimeout(() => {
          if (dragActive && movedDist < 14) {
            isHoldingAttack = true
            onHoldAttack(1, screenToRay(lastX, lastY))
            holdLoop = setInterval(() => {
              if (dragActive && isHoldingAttack) onHoldAttack(2, screenToRay(lastX, lastY))
            }, 200)
          }
        }, 240)
      }
    })
    canvas.addEventListener('pointermove', (e) => {
      if (!dragActive) return
      const dx = e.clientX - lastX
      const dy = e.clientY - lastY
      lastX = e.clientX
      lastY = e.clientY
      movedDist = Math.hypot(e.clientX - startX, e.clientY - startY)
      if (movedDist >= 14 && !isHoldingAttack && holdTimer) {
        clearTimeout(holdTimer)
        holdTimer = 0
      }
      if (freeLook) {
        freeYaw += dx * 0.42
        freePitch = Math.max(-85, Math.min(85, freePitch + dy * 0.35))
      } else if (controlSelf && onLookDelta && !isHoldingAttack) {
        onLookDelta(dx * 0.38, dy * 0.30)
      }
    })
    const endDrag = () => {
      const elapsed = Date.now() - startTs
      const wasTap = dragActive && controlSelf && !freeLook && !isHoldingAttack && movedDist < 12 && elapsed < 240
      const tapRay = wasTap ? screenToRay(startX, startY) : null
      dragActive = false
      clearHoldTimers()
      // 基岩版短按屏幕任意位置：点哪放哪（点击生物=攻击，点击方块=放置/交互，点击天空=使用）
      if (wasTap && tapRay && onTapUse) onTapUse(tapRay)
    }
    canvas.addEventListener('pointerup', endDrag)
    canvas.addEventListener('pointercancel', endDrag)

    let opqBuf = new Float32Array(20000 * 6 * 9)
    let trnBuf = new Float32Array(6000 * 6 * 9)
    let lastEntSig = ''

    function uploadMesh (facesB64, ox, oy, oz) {
      origin = { x: ox, y: oy, z: oz }
      const bytes = decodeB64(facesB64)
      const faceCount = Math.floor(bytes.length / 5)
      const needFloats = faceCount * 6 * 9
      if (opqBuf.length < needFloats) opqBuf = new Float32Array(needFloats)
      if (trnBuf.length < Math.min(needFloats, 2600000)) trnBuf = new Float32Array(needFloats)
      const opq = opqBuf
      const trn = trnBuf
      let opPtr = 0
      let trPtr = 0
      const idxs = [0, 1, 2, 0, 2, 3]
      for (let i = 0; i < faceCount; i++) {
        const b = i * 5
        const dx = (bytes[b] << 24) >> 24
        const dy = (bytes[b + 1] << 24) >> 24
        const dz = (bytes[b + 2] << 24) >> 24
        const dir = bytes[b + 3]
        const cat = bytes[b + 4]
        const verts = FACE_VERTS[dir]
        if (!verts) continue
        const shade = FACE_SHADE[dir] || 0.82
        const alpha = alphaFor(cat)
        const isTrans = alpha < 0.99
        const [u0, v0, u1, v1] = tileUvBounds(tileFor(cat, dir))
        const dst = isTrans ? trn : opq
        let ptr = isTrans ? trPtr : opPtr
        if (ptr + 54 > dst.length) continue
        for (let k = 0; k < 6; k++) {
          const vi = idxs[k]
          const v = verts[vi]
          const uv = QUAD_UV[vi]
          dst[ptr++] = dx + v[0]
          dst[ptr++] = dy + v[1]
          dst[ptr++] = dz + v[2]
          dst[ptr++] = shade
          dst[ptr++] = shade
          dst[ptr++] = shade
          dst[ptr++] = alpha
          dst[ptr++] = uv[0] ? u1 : u0
          dst[ptr++] = uv[1] ? v1 : v0
        }
        if (isTrans) trPtr = ptr
        else opPtr = ptr
      }
      worldVertCount = opPtr / 9
      transVertCount = trPtr / 9
      gl.bindBuffer(gl.ARRAY_BUFFER, vbo)
      gl.bufferData(gl.ARRAY_BUFFER, opq.subarray(0, opPtr), gl.STATIC_DRAW)
      gl.bindBuffer(gl.ARRAY_BUFFER, transVbo)
      gl.bufferData(gl.ARRAY_BUFFER, trn.subarray(0, trPtr), gl.STATIC_DRAW)
    }

    function pushBoxRot (arr, ox, oy, oz, yawRad, lx, by, lz, w, h, d, rgb, frontTile = WHITE_TILE) {
      const cos = Math.cos(yawRad), sin = Math.sin(yawRad)
      const rot = (x, y, z) => [
        ox + x * cos - z * sin,
        oy + by + y,
        oz + x * sin + z * cos
      ]
      const x0 = lx - w / 2, x1 = lx + w / 2
      const z0 = lz - d / 2, z1 = lz + d / 2
      const faces = [
        [rot(x0, h, z0), rot(x0, h, z1), rot(x1, h, z1), rot(x1, h, z0), 1.0, WHITE_TILE],
        [rot(x0, 0, z1), rot(x0, 0, z0), rot(x1, 0, z0), rot(x1, 0, z1), 0.6, WHITE_TILE],
        [rot(x1, 0, z1), rot(x1, 0, z0), rot(x1, h, z0), rot(x1, h, z1), 0.8, WHITE_TILE],
        [rot(x0, 0, z0), rot(x0, 0, z1), rot(x0, h, z1), rot(x0, h, z0), 0.75, WHITE_TILE],
        [rot(x0, 0, z1), rot(x1, 0, z1), rot(x1, h, z1), rot(x0, h, z1), 0.92, frontTile],
        [rot(x1, 0, z0), rot(x0, 0, z0), rot(x0, h, z0), rot(x1, h, z0), 0.85, WHITE_TILE]
      ]
      const idxs = [0, 1, 2, 0, 2, 3]
      for (const f of faces) {
        const s = f[4]
        const tile = f[5]
        const [u0, v0, u1, v1] = tileUvBounds(tile)
        const tint = tile === WHITE_TILE ? rgb : [1, 1, 1]
        for (const vi of idxs) {
          const p = f[vi]
          const uv = QUAD_UV[vi]
          arr.push(p[0], p[1], p[2], tint[0] * s, tint[1] * s, tint[2] * s, 1, uv[0] ? u1 : u0, uv[1] ? v1 : v0)
        }
      }
    }

    function pushMobModel (arr, rx, ry, rz, yawDeg, kind) {
      const yr = -(yawDeg || 0) * Math.PI / 180
      if (kind === 13) { // 掉落物
        pushBoxRot(arr, rx, ry + 0.15, rz, yr, 0, 0, 0, 0.28, 0.28, 0.28, [0.95, 0.82, 0.35])
        return
      }
      if (kind === 1) { // 猪
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.35, 0, 0.56, 0.45, 0.90, [0.94, 0.64, 0.66])
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.45, 0.52, 0.46, 0.44, 0.44, [0.96, 0.68, 0.70])
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.50, 0.76, 0.24, 0.16, 0.08, [0.90, 0.50, 0.56])
        for (const [lx, lz] of [[-0.18, -0.32], [0.18, -0.32], [-0.18, 0.32], [0.18, 0.32]]) {
          pushBoxRot(arr, rx, ry, rz, yr, lx, 0, lz, 0.18, 0.35, 0.18, [0.88, 0.56, 0.60])
        }
        return
      }
      if (kind === 2) { // 牛
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.52, 0, 0.70, 0.58, 1.05, [0.36, 0.25, 0.18])
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.68, 0.60, 0.48, 0.48, 0.44, [0.42, 0.30, 0.22])
        for (const [lx, lz] of [[-0.22, -0.38], [0.22, -0.38], [-0.22, 0.38], [0.22, 0.38]]) {
          pushBoxRot(arr, rx, ry, rz, yr, lx, 0, lz, 0.20, 0.52, 0.20, [0.30, 0.21, 0.15])
        }
        return
      }
      if (kind === 3) { // 羊
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.45, 0, 0.64, 0.52, 0.96, [0.92, 0.92, 0.90])
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.60, 0.55, 0.42, 0.42, 0.42, [0.86, 0.76, 0.66])
        for (const [lx, lz] of [[-0.20, -0.34], [0.20, -0.34], [-0.20, 0.34], [0.20, 0.34]]) {
          pushBoxRot(arr, rx, ry, rz, yr, lx, 0, lz, 0.18, 0.45, 0.18, [0.82, 0.72, 0.62])
        }
        return
      }
      if (kind === 4) { // 鸡
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.24, 0, 0.34, 0.32, 0.46, [0.96, 0.96, 0.96])
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.42, 0.24, 0.24, 0.28, 0.24, [0.98, 0.98, 0.98])
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.48, 0.38, 0.16, 0.08, 0.12, [0.95, 0.68, 0.16])
        pushBoxRot(arr, rx, ry, rz, yr, -0.09, 0, 0, 0.06, 0.24, 0.06, [0.92, 0.72, 0.18])
        pushBoxRot(arr, rx, ry, rz, yr, 0.09, 0, 0, 0.06, 0.24, 0.06, [0.92, 0.72, 0.18])
        return
      }
      if (kind === 7) { // 苦力怕（带苦力怕像素脸）
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.36, 0, 0.48, 0.74, 0.30, [0.26, 0.68, 0.26])
        pushBoxRot(arr, rx, ry, rz, yr, 0, 1.10, 0, 0.48, 0.48, 0.48, [0.28, 0.74, 0.28], FACE_CREEPER)
        for (const [lx, lz] of [[-0.14, -0.18], [0.14, -0.18], [-0.14, 0.18], [0.14, 0.18]]) {
          pushBoxRot(arr, rx, ry, rz, yr, lx, 0, lz, 0.20, 0.36, 0.20, [0.20, 0.56, 0.20])
        }
        return
      }
      if (kind === 8) { // 蜘蛛
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.26, -0.15, 0.64, 0.42, 0.74, [0.22, 0.18, 0.18])
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.28, 0.42, 0.44, 0.36, 0.44, [0.28, 0.20, 0.20])
        for (let s of [-1, 1]) {
          for (let zOff of [-0.28, -0.05, 0.18, 0.36]) {
            pushBoxRot(arr, rx, ry, rz, yr, s * 0.52, 0.16, zOff, 0.48, 0.10, 0.10, [0.16, 0.14, 0.14])
          }
        }
        return
      }
      if (kind === 9) { // 末影人
        pushBoxRot(arr, rx, ry, rz, yr, 0, 1.45, 0, 0.46, 0.74, 0.26, [0.10, 0.10, 0.12])
        pushBoxRot(arr, rx, ry, rz, yr, 0, 2.19, 0, 0.46, 0.46, 0.46, [0.12, 0.12, 0.15])
        pushBoxRot(arr, rx, ry, rz, yr, -0.12, 0, 0, 0.12, 1.45, 0.12, [0.09, 0.09, 0.11])
        pushBoxRot(arr, rx, ry, rz, yr, 0.12, 0, 0, 0.12, 1.45, 0.12, [0.09, 0.09, 0.11])
        return
      }
      if (kind === 12) { // 铁傀儡
        pushBoxRot(arr, rx, ry, rz, yr, 0, 1.0, 0, 0.96, 1.15, 0.52, [0.84, 0.82, 0.78])
        pushBoxRot(arr, rx, ry, rz, yr, 0, 2.15, 0.05, 0.48, 0.56, 0.48, [0.88, 0.86, 0.82])
        pushBoxRot(arr, rx, ry, rz, yr, -0.62, 0.55, 0, 0.24, 1.55, 0.28, [0.78, 0.76, 0.72])
        pushBoxRot(arr, rx, ry, rz, yr, 0.62, 0.55, 0, 0.24, 1.55, 0.28, [0.78, 0.76, 0.72])
        pushBoxRot(arr, rx, ry, rz, yr, -0.24, 0, 0, 0.30, 1.0, 0.30, [0.76, 0.74, 0.70])
        pushBoxRot(arr, rx, ry, rz, yr, 0.24, 0, 0, 0.30, 1.0, 0.30, [0.76, 0.74, 0.70])
        return
      }
      // 人形模板：0=玩家, 5=僵尸, 6=骷髅, 10=村民, 11=狼(略矮)
      let legC = [0.22, 0.26, 0.56], bodyC = [0.20, 0.58, 0.74], headC = [0.92, 0.78, 0.65], headFace = FACE_STEVE
      if (kind === 5) { legC = [0.22, 0.28, 0.55]; bodyC = [0.18, 0.56, 0.62]; headC = [0.34, 0.58, 0.28]; headFace = FACE_ZOMBIE }
      else if (kind === 6) { legC = [0.84, 0.84, 0.82]; bodyC = [0.88, 0.88, 0.86]; headC = [0.92, 0.92, 0.90]; headFace = WHITE_TILE }
      else if (kind === 10) { legC = [0.42, 0.26, 0.16]; bodyC = [0.54, 0.34, 0.20]; headC = [0.82, 0.64, 0.48]; headFace = WHITE_TILE }
      else if (kind === 11) {
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.30, 0, 0.38, 0.36, 0.72, [0.78, 0.78, 0.80])
        pushBoxRot(arr, rx, ry, rz, yr, 0, 0.42, 0.42, 0.34, 0.34, 0.34, [0.84, 0.84, 0.86])
        return
      }
      pushBoxRot(arr, rx, ry, rz, yr, -0.13, 0, 0, 0.22, 0.72, 0.24, legC)
      pushBoxRot(arr, rx, ry, rz, yr, 0.13, 0, 0, 0.22, 0.72, 0.24, legC)
      pushBoxRot(arr, rx, ry, rz, yr, 0, 0.72, 0, 0.48, 0.72, 0.26, bodyC)
      pushBoxRot(arr, rx, ry, rz, yr, -0.35, 0.72, 0, 0.20, 0.70, 0.22, bodyC)
      pushBoxRot(arr, rx, ry, rz, yr, 0.35, 0.72, 0, 0.20, 0.70, 0.22, bodyC)
      pushBoxRot(arr, rx, ry, rz, yr, 0, 1.44, 0, 0.46, 0.46, 0.46, headC, headFace)
    }

    function uploadEntities (entities) {
      const arr = []
      if (Array.isArray(entities)) {
        for (const e of entities) {
          const rx = e.x - origin.x
          const ry = e.y - origin.y
          const rz = e.z - origin.z
          pushMobModel(arr, rx, ry, rz, e.yaw || 0, e.mobKind || 0)
        }
      }
      entVertCount = arr.length / 9
      gl.bindBuffer(gl.ARRAY_BUFFER, entVbo)
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(arr), gl.DYNAMIC_DRAW)
    }

    function drawBuffer (buf, count) {
      if (count <= 0) return
      gl.bindBuffer(gl.ARRAY_BUFFER, buf)
      const stride = 9 * 4
      gl.enableVertexAttribArray(locPos)
      gl.vertexAttribPointer(locPos, 3, gl.FLOAT, false, stride, 0)
      gl.enableVertexAttribArray(locCol)
      gl.vertexAttribPointer(locCol, 4, gl.FLOAT, false, stride, 3 * 4)
      gl.enableVertexAttribArray(locUv)
      gl.vertexAttribPointer(locUv, 2, gl.FLOAT, false, stride, 7 * 4)
      gl.drawArrays(gl.TRIANGLES, 0, count)
    }

    function renderFrame () {
      if (!running) return
      const dpr = Math.min(window.devicePixelRatio || 1, 1.35)
      const w = Math.max(1, Math.floor(canvas.clientWidth * dpr))
      const h = Math.max(1, Math.floor(canvas.clientHeight * dpr))
      if (canvas.width !== w || canvas.height !== h) {
        canvas.width = w
        canvas.height = h
      }

      gl.viewport(0, 0, w, h)
      gl.depthMask(true)
      gl.clearColor(sky[0], sky[1], sky[2], 1.0)
      gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT)
      gl.enable(gl.DEPTH_TEST)
      gl.enable(gl.CULL_FACE)
      gl.cullFace(gl.BACK)

      const yawDeg = freeLook ? freeYaw : cam.yaw
      const pitchDeg = freeLook ? freePitch : cam.pitch
      const yawRad = yawDeg * Math.PI / 180
      const pitchRad = pitchDeg * Math.PI / 180
      const fx = -Math.sin(yawRad) * Math.cos(pitchRad)
      const fy = -Math.sin(pitchRad)
      const fz = Math.cos(yawRad) * Math.cos(pitchRad)

      const ex = (cam.x - origin.x) + (freeLook ? -fx * 5.0 : 0)
      const ey = (cam.y - origin.y) + 1.62 + (freeLook ? -fy * 5.0 + 1.0 : 0)
      const ez = (cam.z - origin.z) + (freeLook ? -fz * 5.0 : 0)
      const tx = freeLook ? (cam.x - origin.x) : (ex + fx)
      const ty = freeLook ? (cam.y - origin.y + 1.2) : (ey + fy)
      const tz = freeLook ? (cam.z - origin.z) : (ez + fz)

      const proj = mat4Perspective(70 * Math.PI / 180, w / h, 0.1, 180.0)
      const view = mat4LookAt(ex, ey, ez, tx, ty, tz)
      const mvp = mat4Mul(proj, view)

      const radius = Math.sqrt(Math.max(1, maxChunks))
      gl.useProgram(prog)
      gl.activeTexture(gl.TEXTURE0)
      gl.bindTexture(gl.TEXTURE_2D, atlasTex)
      gl.uniform1i(locTex, 0)
      gl.uniformMatrix4fv(locMvp, false, mvp)
      gl.uniform3f(locSky, sky[0], sky[1], sky[2])
      gl.uniform2f(locFog, 10.0 + radius * 6.5, 18.0 + radius * 8.0)

      // Pass 1: 不透明方块与实体（写入深度缓冲）
      gl.disable(gl.BLEND)
      gl.depthMask(true)
      drawBuffer(vbo, worldVertCount)
      drawBuffer(entVbo, entVertCount)

      // Pass 2: 半透明水与玻璃（开启混合且不遮挡后方地形深度）
      if (transVertCount > 0) {
        gl.enable(gl.BLEND)
        gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA)
        gl.depthMask(false)
        drawBuffer(transVbo, transVertCount)
        gl.depthMask(true)
      }

      rafId = requestAnimationFrame(renderFrame)
    }

    return {
      start () {
        if (running) return
        running = true
        rafId = requestAnimationFrame(renderFrame)
      },
      stop () {
        running = false
        if (rafId) { cancelAnimationFrame(rafId); rafId = 0 }
      },
      setFreeLook (on) {
        freeLook = !!on
        if (freeLook) {
          freeYaw = cam.yaw
          freePitch = Math.max(-60, Math.min(60, cam.pitch + 12))
        }
      },
      setControlSelf (on) {
        controlSelf = !!on
      },
      update (snap) {
        if (!snap) return
        cam = { x: snap.x || 0, y: snap.y || 64, z: snap.z || 0, yaw: snap.yaw || 0, pitch: snap.pitch || 0 }
        sky = skyForTime(snap.timeSlot)
        if (snap.maxChunks) maxChunks = snap.maxChunks
        if (snap.facesB64 !== undefined) {
          uploadMesh(snap.facesB64, snap.originX || 0, snap.originY || 64, snap.originZ || 0)
        }
        const entList = snap.entities || []
        const entSig = `${origin.x},${origin.y},${origin.z}|` + entList.map(e => `${e.mobKind}:${e.x},${e.y},${e.z},${e.yaw}`).join(';')
        if (entSig !== lastEntSig) {
          lastEntSig = entSig
          uploadEntities(entList)
        }
      }
    }
  }

  return { create }
})()
