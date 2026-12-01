import * as THREE from 'three';
import { MMDLoader } from 'three/addons/loaders/MMDLoader.js';
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js';

const container = document.getElementById('canvas-container');
const badge = document.getElementById('loading-badge');

function setBadge(text, autoHideMs = 0) {
  if (!text) {
    badge.style.opacity = '0';
    return;
  }
  badge.textContent = text;
  badge.style.opacity = '1';
  if (autoHideMs > 0) {
    setTimeout(() => {
      if (badge.textContent === text) badge.style.opacity = '0';
    }, autoHideMs);
  }
}

// =========================================================
// Three.js Renderer, Scene & Lighting (Optimized for Mobile Overlay)
// =========================================================
const scene = new THREE.Scene();
const camera = new THREE.PerspectiveCamera(30, Math.max(container.clientWidth, 1) / Math.max(container.clientHeight, 1), 0.1, 100);
camera.position.set(0, 1.15, 3.85);

const renderer = new THREE.WebGLRenderer({
  alpha: true,
  antialias: true,
  powerPreference: 'default',
  preserveDrawingBuffer: false
});
renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 1.75));
renderer.setSize(container.clientWidth || 300, container.clientHeight || 420);
renderer.setClearColor(0x000000, 0);
renderer.outputColorSpace = THREE.SRGBColorSpace;
renderer.shadowMap.enabled = false;
container.appendChild(renderer.domElement);

// Balanced anime-friendly studio lighting
const hemiLight = new THREE.HemisphereLight(0xfff7ff, 0x8ea2d8, 1.35);
hemiLight.position.set(0, 4, 2);
scene.add(hemiLight);

const dirLight = new THREE.DirectionalLight(0xffffff, 1.15);
dirLight.position.set(1.6, 2.8, 3.2);
scene.add(dirLight);

const rimLight = new THREE.DirectionalLight(0xd9c2ff, 0.55);
rimLight.position.set(-2.0, 2.0, -2.2);
scene.add(rimLight);

// =========================================================
// State & Calibration (Per-Model Auto-Adaptation)
// =========================================================
const state = {
  motionStyle: 'graceful', // graceful | energetic | cool | relaxed
  emotion: 'neutral',      // neutral | happy | thinking | surprised | sad | angry
  emotionTimer: 0,
  speakingTimer: 0,
  gestureType: 'none',     // none | nod | wave | bow
  gestureTimer: 0,
  calibration: {
    armSpreadDeg: 0,       // -40 .. +40 degrees
    zoom: 1.0,             // 0.5 .. 1.7
    offsetY: 0.0,          // -0.5 .. +0.5
    motionScale: 1.0       // 0.0 .. 1.5
  },
  isPaused: false
};

let currentRoot = null;
let rig = null;
let proceduralParts = null;

// =========================================================
// Smart Bone & Morph Resolver (Handles PMX / VRM / GLB Differences)
// =========================================================
const BONE_RULES = {
  center: {
    exact: ['センター', 'グルーブ', 'hips', 'pelvis', 'root', 'mixamorig:hips'],
    fuzzy: ['center', 'groove', 'hips', 'pelvis']
  },
  spine: {
    exact: ['上半身', 'spine', 'torso', 'mixamorig:spine'],
    fuzzy: ['上半身', 'spine']
  },
  chest: {
    exact: ['上半身2', 'upperchest', 'chest', 'spine1', 'spine2', 'mixamorig:spine2'],
    fuzzy: ['上半身2', 'upperchest', 'chest']
  },
  neck: {
    exact: ['首', 'neck', 'mixamorig:neck'],
    fuzzy: ['neck', '首']
  },
  head: {
    exact: ['頭', 'head', 'mixamorig:head'],
    fuzzy: ['head', '頭']
  },
  leftShoulder: {
    exact: ['左肩', 'leftshoulder', 'shoulder_l', 'l_shoulder', 'mixamorig:leftshoulder'],
    fuzzy: ['左肩', 'leftshoulder', 'shoulder_l']
  },
  leftArm: {
    exact: ['左腕', 'leftupperarm', 'leftarm', 'upper_arm.l', 'arm_l', 'l_upperarm', 'mixamorig:leftarm'],
    fuzzy: ['左腕', 'leftupperarm', 'leftarm']
  },
  leftElbow: {
    exact: ['左ひじ', 'leftlowerarm', 'leftforearm', 'forearm.l', 'elbow_l', 'l_lowerarm', 'mixamorig:leftforearm'],
    fuzzy: ['左ひじ', 'leftlowerarm', 'leftforearm']
  },
  leftWrist: {
    exact: ['左手首', 'lefthand', 'hand.l', 'wrist_l', 'mixamorig:lefthand'],
    fuzzy: ['左手首', 'lefthand']
  },
  rightShoulder: {
    exact: ['右肩', 'rightshoulder', 'shoulder_r', 'r_shoulder', 'mixamorig:rightshoulder'],
    fuzzy: ['右肩', 'rightshoulder', 'shoulder_r']
  },
  rightArm: {
    exact: ['右腕', 'rightupperarm', 'rightarm', 'upper_arm.r', 'arm_r', 'r_upperarm', 'mixamorig:rightarm'],
    fuzzy: ['右腕', 'rightupperarm', 'rightarm']
  },
  rightElbow: {
    exact: ['右ひじ', 'rightlowerarm', 'rightforearm', 'forearm.r', 'elbow_r', 'r_lowerarm', 'mixamorig:rightforearm'],
    fuzzy: ['右ひじ', 'rightlowerarm', 'rightforearm']
  },
  rightWrist: {
    exact: ['右手首', 'righthand', 'hand.r', 'wrist_r', 'mixamorig:righthand'],
    fuzzy: ['右手首', 'righthand']
  },
  eyes: {
    exact: ['両目', 'eyes'],
    fuzzy: ['両目']
  }
};

const IGNORE_SUBSTRINGS = ['捩', 'twist', 'ik', 'ｉｋ', 'dummy', 'ダミー', '先', '戻', '肩p', '肩c', '腕s', '+'];

function isHelperBone(name) {
  const lower = name.toLowerCase();
  return IGNORE_SUBSTRINGS.some(sub => lower.includes(sub));
}

function collectAllBones(root) {
  const seen = new Set();
  const list = [];
  root.traverse((obj) => {
    if (obj.isSkinnedMesh && obj.skeleton && obj.skeleton.bones) {
      for (const b of obj.skeleton.bones) {
        if (!seen.has(b)) {
          seen.add(b);
          list.push(b);
        }
      }
    }
    if (obj.isBone && !seen.has(obj)) {
      seen.add(obj);
      list.push(obj);
    }
  });
  return list;
}

function resolveBones(allBones) {
  const mapped = {};
  for (const [key, rule] of Object.entries(BONE_RULES)) {
    // Pass 1: exact match (case-insensitive)
    let found = allBones.find(b => {
      const n = (b.name || '').trim().toLowerCase();
      return rule.exact.some(ex => n === ex.toLowerCase());
    });
    // Pass 2: fuzzy match excluding helper/twist/IK bones
    if (!found) {
      found = allBones.find(b => {
        const n = (b.name || '').trim();
        if (isHelperBone(n)) return false;
        const lower = n.toLowerCase();
        return rule.fuzzy.some(fz => lower.includes(fz.toLowerCase()));
      });
    }
    if (found) mapped[key] = found;
  }
  return mapped;
}

const MORPH_GROUPS = {
  blink: ['まばたき', 'blink', 'wink', 'eye_close', 'close'],
  smile: ['笑い', 'smile', 'happy', 'joy', 'にやり', '口角上げ'],
  surprised: ['びっくり', 'surprise', 'surprised', 'shock', '瞳小'],
  sad: ['困る', 'sad', 'sorrow', 'trouble'],
  angry: ['怒り', 'angry', 'mad', 'ｷﾘｯ'],
  mouthA: ['あ', 'あ２', 'aa', 'a', 'vrc.v_aa', 'mouth_a'],
  mouthI: ['い', 'ih', 'i', 'vrc.v_ih', 'mouth_i'],
  mouthU: ['う', 'ou', 'u', 'vrc.v_ou', 'mouth_u'],
  mouthE: ['え', 'ee', 'e', 'vrc.v_e', 'mouth_e'],
  mouthO: ['お', 'oh', 'o', 'vrc.v_oh', 'mouth_o']
};

function collectMorphTargets(root) {
  const targets = {};
  for (const group of Object.keys(MORPH_GROUPS)) targets[group] = [];

  root.traverse((obj) => {
    if (!obj.isMesh || !obj.morphTargetDictionary || !obj.morphTargetInfluences) return;
    const dict = obj.morphTargetDictionary;
    for (const [group, candidates] of Object.entries(MORPH_GROUPS)) {
      let chosenIdx = -1;
      for (const cand of candidates) {
        if (cand in dict) {
          chosenIdx = dict[cand];
          break;
        }
      }
      if (chosenIdx < 0) {
        const keys = Object.keys(dict);
        for (const cand of candidates) {
          const hit = keys.find(k => k.toLowerCase() === cand.toLowerCase());
          if (hit !== undefined) {
            chosenIdx = dict[hit];
            break;
          }
        }
      }
      if (chosenIdx >= 0) {
        targets[group].push({ influences: obj.morphTargetInfluences, index: chosenIdx });
      }
    }
  });
  return targets;
}

/**
 * World-space rotation helper that works on ANY bone coordinate system (PMX, VRM, Mixamo).
 * Applies a world-space delta quaternion on top of the bone's rest quaternion.
 */
function applyWorldDelta(boneInfo, worldAxis, angleRad) {
  if (!boneInfo || Math.abs(angleRad) < 1e-5) return;
  const qWorld = new THREE.Quaternion().setFromAxisAngle(worldAxis, angleRad);
  const qLocalDelta = boneInfo.invParentWorldQuat.clone()
    .multiply(qWorld)
    .multiply(boneInfo.parentWorldQuat);
  boneInfo.bone.quaternion.multiply(qLocalDelta);
}

/**
 * Auto-detects T-pose vs A-pose and body proportions so arms rest naturally
 * without clipping into dresses/torsos or sticking out horizontally.
 */
function buildAdaptiveRig(root) {
  root.updateMatrixWorld(true);
  const allBones = collectAllBones(root);
  const mapped = resolveBones(allBones);
  const morphs = collectMorphTargets(root);

  const boneInfos = {};
  for (const [key, bone] of Object.entries(mapped)) {
    const parentWorldQuat = new THREE.Quaternion();
    if (bone.parent) {
      bone.parent.getWorldQuaternion(parentWorldQuat);
    }
    boneInfos[key] = {
      bone,
      restQuat: bone.quaternion.clone(),
      restPos: bone.position.clone(),
      parentWorldQuat,
      invParentWorldQuat: parentWorldQuat.clone().invert()
    };
  }

  // Detect arm rest angles automatically from arm -> elbow vector
  const down = new THREE.Vector3(0, -1, 0);
  const armDrop = {
    left: { axis: new THREE.Vector3(0, 0, -1), autoAngle: 0 },
    right: { axis: new THREE.Vector3(0, 0, 1), autoAngle: 0 }
  };

  function analyzeArm(side, armKey, elbowKey) {
    const aInfo = boneInfos[armKey];
    const eInfo = boneInfos[elbowKey];
    if (!aInfo || !eInfo) return;

    const pArm = new THREE.Vector3();
    const pElbow = new THREE.Vector3();
    aInfo.bone.getWorldPosition(pArm);
    eInfo.bone.getWorldPosition(pElbow);
    const dir = pElbow.sub(pArm);
    if (dir.lengthSq() < 1e-6) return;
    dir.normalize();

    const angleFromDown = dir.angleTo(down); // ~1.57 rad (90 deg) for T-pose, ~0.92 rad (52 deg) for MMD A-pose
    const axis = new THREE.Vector3().crossVectors(dir, down);
    if (axis.lengthSq() > 1e-6) {
      axis.normalize();
      armDrop[side].axis.copy(axis);
    }
    // Target ~26 deg from straight down (comfortable clearance for skirts/dresses like Dorothy)
    const targetFromDown = THREE.MathUtils.degToRad(26);
    armDrop[side].autoAngle = Math.max(0, angleFromDown - targetFromDown);
  }

  analyzeArm('left', 'leftArm', 'leftElbow');
  analyzeArm('right', 'rightArm', 'rightElbow');

  // Detect natural chest/head height for smart camera framing
  const box = new THREE.Box3().setFromObject(root);
  const size = new THREE.Vector3();
  box.getSize(size);

  const morphValues = {};
  for (const k of Object.keys(MORPH_GROUPS)) morphValues[k] = 0;

  return {
    boneInfos,
    morphs,
    morphValues,
    armDrop,
    height: size.y || 1.85,
    detectedBoneCount: Object.keys(boneInfos).length,
    detectedMorphCount: Object.values(morphs).filter(arr => arr.length > 0).length
  };
}

function clearCurrentModel() {
  if (currentRoot) {
    scene.remove(currentRoot);
    currentRoot.traverse((obj) => {
      if (obj.geometry) obj.geometry.dispose();
      if (obj.material) {
        const mats = Array.isArray(obj.material) ? obj.material : [obj.material];
        for (const m of mats) m.dispose();
      }
    });
    currentRoot = null;
  }
  rig = null;
  proceduralParts = null;
}

/**
 * Normalizes ANY model's height to 1.85 units and aligns feet to y = 0.
 */
function normalizeAndMount(modelRoot) {
  const wrapper = new THREE.Group();
  wrapper.add(modelRoot);

  // Clean up hidden zero-alpha meshes (common in game-ripped PMX like 体（隐）)
  modelRoot.traverse((obj) => {
    if (!obj.isMesh) return;
    const mats = Array.isArray(obj.material) ? obj.material : [obj.material];
    mats.forEach((m) => {
      if (!m) return;
      if (typeof m.opacity === 'number' && m.opacity <= 0.01) {
        m.visible = false;
      }
      if (m.side !== THREE.DoubleSide) {
        m.side = THREE.DoubleSide;
      }
      // Prevent pitch-black ambient on PMX materials
      if (m.emissive && m.emissive.r === 0 && m.emissive.g === 0 && m.emissive.b === 0) {
        m.emissive.setRGB(0.06, 0.06, 0.08);
      }
    });
  });

  wrapper.updateMatrixWorld(true);
  const box = new THREE.Box3().setFromObject(wrapper);
  const size = new THREE.Vector3();
  const center = new THREE.Vector3();
  box.getSize(size);
  box.getCenter(center);

  const targetHeight = 1.85;
  const maxHeight = Math.max(size.y, 0.01);
  const scale = targetHeight / maxHeight;
  modelRoot.scale.multiplyScalar(scale);

  wrapper.updateMatrixWorld(true);
  const box2 = new THREE.Box3().setFromObject(wrapper);
  const center2 = new THREE.Vector3();
  box2.getCenter(center2);

  modelRoot.position.x -= center2.x;
  modelRoot.position.z -= center2.z;
  modelRoot.position.y -= box2.min.y;

  scene.add(wrapper);
  currentRoot = wrapper;
  rig = buildAdaptiveRig(modelRoot);
  updateCameraFromCalibration();

  if (window.AndroidBridge && window.AndroidBridge.onModelLoaded) {
    window.AndroidBridge.onModelLoaded(
      `読込完了 (ボーン自動認識: ${rig.detectedBoneCount}部位 / 表情: ${rig.detectedMorphCount}種)`
    );
  }
}

// =========================================================
// Built-in Lightweight Procedural Mascot (Offline / Ultra-Light)
// =========================================================
function buildProceduralMascot() {
  clearCurrentModel();
  const root = new THREE.Group();

  const bodyMat = new THREE.MeshStandardMaterial({ color: 0xe8ecff, roughness: 0.35, metalness: 0.1 });
  const accentMat = new THREE.MeshStandardMaterial({ color: 0x8a9bff, roughness: 0.3, metalness: 0.2 });
  const skinMat = new THREE.MeshStandardMaterial({ color: 0xffe6dc, roughness: 0.45 });
  const eyeMat = new THREE.MeshStandardMaterial({ color: 0x262d47, roughness: 0.1 });
  const pinkMat = new THREE.MeshStandardMaterial({ color: 0xf48fb1, roughness: 0.35 });

  const bodyGroup = new THREE.Group();
  root.add(bodyGroup);

  const dress = new THREE.Mesh(new THREE.ConeGeometry(0.42, 0.95, 24), bodyMat);
  dress.position.y = 0.55;
  bodyGroup.add(dress);

  const collar = new THREE.Mesh(new THREE.TorusGeometry(0.18, 0.045, 12, 24), accentMat);
  collar.rotation.x = Math.PI / 2;
  collar.position.y = 0.98;
  bodyGroup.add(collar);

  const headGroup = new THREE.Group();
  headGroup.position.y = 1.28;
  bodyGroup.add(headGroup);

  const head = new THREE.Mesh(new THREE.SphereGeometry(0.28, 24, 24), skinMat);
  headGroup.add(head);

  const hair = new THREE.Mesh(new THREE.SphereGeometry(0.305, 24, 24, 0, Math.PI * 2, 0, Math.PI * 0.65), pinkMat);
  hair.position.y = 0.03;
  headGroup.add(hair);

  const eyeL = new THREE.Mesh(new THREE.SphereGeometry(0.036, 12, 12), eyeMat);
  eyeL.position.set(0.095, -0.01, 0.25);
  const eyeR = eyeL.clone();
  eyeR.position.x = -0.095;
  headGroup.add(eyeL, eyeR);

  const mouth = new THREE.Mesh(new THREE.SphereGeometry(0.025, 10, 10), pinkMat);
  mouth.scale.set(1.2, 0.4, 0.5);
  mouth.position.set(0, -0.105, 0.255);
  headGroup.add(mouth);

  const armL = new THREE.Mesh(new THREE.CapsuleGeometry(0.055, 0.32, 8, 12), bodyMat);
  armL.position.set(0.28, 0.85, 0);
  armL.rotation.z = 0.38;
  const armR = armL.clone();
  armR.position.x = -0.28;
  armR.rotation.z = -0.38;
  bodyGroup.add(armL, armR);

  scene.add(root);
  currentRoot = root;
  proceduralParts = { bodyGroup, headGroup, eyeL, eyeR, mouth, armL, armR };
  updateCameraFromCalibration();
  setBadge('', 0);
}

// =========================================================
// Model Loader Entry Point (Called from Android Kotlin)
// =========================================================
async function loadModelUrl(url, modelType) {
  if (!url || url.startsWith('procedural://')) {
    buildProceduralMascot();
    return;
  }

  setBadge('3Dモデル読込中...');
  clearCurrentModel();

  const lowerType = (modelType || '').toLowerCase();
  const isPmx = lowerType === 'pmx' || lowerType === 'pmd' || /\.pm[xd](\?|$)/i.test(url);

  const manager = new THREE.LoadingManager();
  manager.onError = (failedUrl) => {
    console.warn('Asset load warning:', failedUrl);
  };

  try {
    if (isPmx) {
      const loader = new MMDLoader(manager);
      loader.load(
        url,
        (mesh) => {
          normalizeAndMount(mesh);
          setBadge('モデル準備完了', 1600);
        },
        (xhr) => {
          if (xhr.total > 0) {
            const pct = Math.min(99, Math.round((xhr.loaded / xhr.total) * 100));
            setBadge(`読込中 ${pct}%`);
          }
        },
        (err) => {
          console.error('PMX load error:', err);
          setBadge('読込失敗・簡易モデル表示', 3000);
          buildProceduralMascot();
        }
      );
    } else {
      const loader = new GLTFLoader(manager);
      loader.load(
        url,
        (gltf) => {
          const obj = gltf.scene || gltf.scenes[0];
          // VRM 0.x models face -Z by default; rotate 180 deg to face camera (+Z)
          if (/\.vrm(\?|$)/i.test(url) || lowerType === 'vrm') {
            obj.rotation.y = Math.PI;
          }
          normalizeAndMount(obj);
          setBadge('モデル準備完了', 1600);
        },
        undefined,
        (err) => {
          console.error('GLTF/VRM load error:', err);
          setBadge('読込失敗・簡易モデル表示', 3000);
          buildProceduralMascot();
        }
      );
    }
  } catch (e) {
    console.error(e);
    buildProceduralMascot();
  }
}

function updateCameraFromCalibration() {
  const c = state.calibration;
  const baseDist = 3.55;
  const dist = baseDist / Math.max(0.45, Math.min(1.8, c.zoom));
  const lookY = 1.12 + c.offsetY;
  camera.position.set(0, lookY + 0.06, dist);
  camera.lookAt(0, lookY, 0);
}

// =========================================================
// Personality Motion & Animation Loop (30fps Idle / 50fps Active)
// =========================================================
const AXIS_X = new THREE.Vector3(1, 0, 0);
const AXIS_Y = new THREE.Vector3(0, 1, 0);
const AXIS_Z = new THREE.Vector3(0, 0, 1);

const PROFILES = {
  graceful: {
    breathSpeed: 1.5,
    breathAmp: 0.032,
    swaySpeed: 0.7,
    swayAmp: 0.028,
    headTiltAmp: 0.045,
    headYawAmp: 0.065,
    armSwayAmp: 0.025,
    elbowBend: 0.16,
    bounceAmp: 0.008,
    blinkInterval: 4.4
  },
  energetic: {
    breathSpeed: 2.8,
    breathAmp: 0.055,
    swaySpeed: 1.85,
    swayAmp: 0.055,
    headTiltAmp: 0.095,
    headYawAmp: 0.12,
    armSwayAmp: 0.075,
    elbowBend: 0.28,
    bounceAmp: 0.032,
    blinkInterval: 3.1
  },
  cool: {
    breathSpeed: 1.15,
    breathAmp: 0.022,
    swaySpeed: 0.45,
    swayAmp: 0.015,
    headTiltAmp: 0.025,
    headYawAmp: 0.045,
    armSwayAmp: 0.012,
    elbowBend: 0.09,
    bounceAmp: 0.003,
    blinkInterval: 5.2
  },
  relaxed: {
    breathSpeed: 1.0,
    breathAmp: 0.038,
    swaySpeed: 0.55,
    swayAmp: 0.048,
    headTiltAmp: 0.065,
    headYawAmp: 0.055,
    armSwayAmp: 0.035,
    elbowBend: 0.14,
    bounceAmp: 0.012,
    blinkInterval: 5.8
  }
};

let blinkCooldown = 2.5;
let blinkPhase = 0;
let lastFrameTime = performance.now();
let elapsed = 0;

function setMorphWeight(group, targetWeight, lerpSpeed) {
  if (!rig) return;
  const cur = rig.morphValues[group] || 0;
  const next = cur + (targetWeight - cur) * Math.min(1, lerpSpeed);
  rig.morphValues[group] = next;
  const list = rig.morphs[group];
  if (!list) return;
  for (const item of list) {
    item.influences[item.index] = next;
  }
}

function animateRig(t, dt) {
  if (!rig) return;
  const prof = PROFILES[state.motionStyle] || PROFILES.graceful;
  const mScale = state.calibration.motionScale;
  const b = rig.boneInfos;

  // Reset mapped bones to their rest pose first
  for (const info of Object.values(b)) {
    info.bone.quaternion.copy(info.restQuat);
  }

  // Subtle vertical root breathing/bounce
  if (currentRoot) {
    const bounce = Math.sin(t * prof.breathSpeed) * prof.bounceAmp * mScale;
    currentRoot.position.y = bounce;
  }

  // Spine & Chest breathing + sway
  const breath = Math.sin(t * prof.breathSpeed) * prof.breathAmp * mScale;
  const swayZ = Math.sin(t * prof.swaySpeed) * prof.swayAmp * mScale;
  const swayY = Math.cos(t * prof.swaySpeed * 0.7) * prof.swayAmp * 0.9 * mScale;

  applyWorldDelta(b.spine, AXIS_X, breath * 0.6);
  applyWorldDelta(b.spine, AXIS_Z, swayZ);
  applyWorldDelta(b.spine, AXIS_Y, swayY);

  applyWorldDelta(b.chest, AXIS_X, breath * 0.8);
  applyWorldDelta(b.chest, AXIS_Z, swayZ * 0.5);

  // Head & Neck expression + gesture
  let headPitch = Math.sin(t * prof.breathSpeed * 0.8 + 0.5) * 0.03 * mScale;
  let headYaw = Math.sin(t * prof.swaySpeed * 0.65) * prof.headYawAmp * mScale;
  let headRoll = Math.sin(t * prof.swaySpeed * 0.9 + 1.1) * prof.headTiltAmp * mScale;

  if (state.emotion === 'thinking') {
    headRoll += 0.12 * mScale;
    headPitch -= 0.05 * mScale;
  } else if (state.emotion === 'happy') {
    headRoll += Math.sin(t * 4.5) * 0.06 * mScale;
  } else if (state.emotion === 'surprised') {
    headPitch -= 0.07 * mScale;
  }

  if (state.gestureTimer > 0) {
    const gSin = Math.sin(state.gestureTimer * Math.PI * 3.0);
    if (state.gestureType === 'nod') {
      headPitch += Math.abs(gSin) * 0.18 * mScale;
    } else if (state.gestureType === 'bow') {
      applyWorldDelta(b.spine, AXIS_X, Math.sin(Math.min(1, state.gestureTimer) * Math.PI) * 0.16 * mScale);
      headPitch += 0.12 * mScale;
    }
  }

  applyWorldDelta(b.neck, AXIS_X, headPitch * 0.45);
  applyWorldDelta(b.neck, AXIS_Y, headYaw * 0.4);
  applyWorldDelta(b.head, AXIS_X, headPitch * 0.55);
  applyWorldDelta(b.head, AXIS_Y, headYaw * 0.6);
  applyWorldDelta(b.head, AXIS_Z, headRoll);

  // Arms: Automatic T-pose/A-pose relaxation + user dress-clearance calibration
  const spreadRad = THREE.MathUtils.degToRad(state.calibration.armSpreadDeg);
  const armWave = Math.sin(t * prof.swaySpeed + 0.4) * prof.armSwayAmp * mScale;

  if (b.leftArm) {
    const dropL = Math.max(-0.5, rig.armDrop.left.autoAngle - spreadRad);
    applyWorldDelta(b.leftArm, rig.armDrop.left.axis, dropL + armWave);
    applyWorldDelta(b.leftArm, AXIS_Y, 0.06);
  }
  if (b.rightArm) {
    let dropR = Math.max(-0.5, rig.armDrop.right.autoAngle - spreadRad);
    // Cheerful wave gesture on right arm
    if (state.gestureTimer > 0 && state.gestureType === 'wave') {
      dropR -= 0.85 * mScale;
      applyWorldDelta(b.rightArm, AXIS_Z, Math.sin(t * 9.0) * 0.22 * mScale);
    }
    applyWorldDelta(b.rightArm, rig.armDrop.right.axis, dropR - armWave);
    applyWorldDelta(b.rightArm, AXIS_Y, -0.06);
  }

  // Gentle elbow bend for natural hands
  if (b.leftElbow) {
    applyWorldDelta(b.leftElbow, AXIS_Y, prof.elbowBend * mScale);
    applyWorldDelta(b.leftElbow, AXIS_X, -0.08 * mScale);
  }
  if (b.rightElbow) {
    applyWorldDelta(b.rightElbow, AXIS_Y, -prof.elbowBend * mScale);
    applyWorldDelta(b.rightElbow, AXIS_X, -0.08 * mScale);
  }

  // Blinking
  blinkCooldown -= dt;
  if (blinkCooldown <= 0) {
    blinkPhase = 1.0;
    blinkCooldown = prof.blinkInterval * (0.7 + Math.random() * 0.6);
  }
  let blinkVal = 0;
  if (blinkPhase > 0) {
    blinkPhase = Math.max(0, blinkPhase - dt * 5.5);
    blinkVal = Math.sin(blinkPhase * Math.PI);
  }
  setMorphWeight('blink', blinkVal, 0.65);

  // Emotions
  setMorphWeight('smile', state.emotion === 'happy' ? 0.72 : (state.motionStyle === 'graceful' ? 0.14 : 0), 0.15);
  setMorphWeight('surprised', state.emotion === 'surprised' ? 0.65 : 0, 0.2);
  setMorphWeight('sad', state.emotion === 'sad' ? 0.6 : 0, 0.18);
  setMorphWeight('angry', state.emotion === 'angry' ? 0.55 : 0, 0.18);

  // Lip-sync while speaking
  if (state.speakingTimer > 0) {
    const vA = Math.max(0, Math.sin(t * 14.5)) * 0.68;
    const vI = Math.max(0, Math.sin(t * 11.2 + 2.1)) * 0.35;
    const vO = Math.max(0, Math.cos(t * 9.4 + 1.0)) * 0.42;
    setMorphWeight('mouthA', vA, 0.55);
    setMorphWeight('mouthI', vI, 0.55);
    setMorphWeight('mouthO', vO, 0.55);
  } else {
    setMorphWeight('mouthA', 0, 0.35);
    setMorphWeight('mouthI', 0, 0.35);
    setMorphWeight('mouthO', 0, 0.35);
  }
}

function animateProcedural(t) {
  if (!proceduralParts) return;
  const prof = PROFILES[state.motionStyle] || PROFILES.graceful;
  const m = state.calibration.motionScale;
  proceduralParts.bodyGroup.position.y = Math.sin(t * prof.breathSpeed) * 0.04 * m;
  proceduralParts.bodyGroup.rotation.z = Math.sin(t * prof.swaySpeed) * prof.swayAmp * m;
  proceduralParts.headGroup.rotation.z = Math.sin(t * prof.swaySpeed * 0.9) * prof.headTiltAmp * m;
  proceduralParts.headGroup.rotation.y = Math.sin(t * prof.swaySpeed * 0.6) * prof.headYawAmp * m;
  const talkOpen = state.speakingTimer > 0 ? (0.4 + Math.abs(Math.sin(t * 15)) * 1.4) : 0.35;
  proceduralParts.mouth.scale.y = talkOpen;
}

function loop(now) {
  requestAnimationFrame(loop);
  if (state.isPaused) return;

  const isActive = state.speakingTimer > 0 || state.gestureTimer > 0;
  const minInterval = isActive ? 20 : 33; // ~50fps active, ~30fps idle to save battery
  const deltaMs = now - lastFrameTime;
  if (deltaMs < minInterval) return;

  const dt = Math.min(0.1, deltaMs / 1000);
  lastFrameTime = now;
  elapsed += dt;

  if (state.speakingTimer > 0) state.speakingTimer = Math.max(0, state.speakingTimer - dt);
  if (state.gestureTimer > 0) state.gestureTimer = Math.max(0, state.gestureTimer - dt);
  if (state.emotionTimer > 0) {
    state.emotionTimer = Math.max(0, state.emotionTimer - dt);
    if (state.emotionTimer === 0) state.emotion = 'neutral';
  }

  if (rig) {
    animateRig(elapsed, dt);
  } else if (proceduralParts) {
    animateProcedural(elapsed);
  }

  renderer.render(scene, camera);
}

requestAnimationFrame(loop);

window.addEventListener('resize', () => {
  const w = Math.max(container.clientWidth, 1);
  const h = Math.max(container.clientHeight, 1);
  camera.aspect = w / h;
  camera.updateProjectionMatrix();
  renderer.setSize(w, h);
});

// =========================================================
// Global API Exposed to Android WebView (evaluateJavascript)
// =========================================================
window.MascotAPI = {
  loadModel(url, type) {
    loadModelUrl(url, type);
  },
  setMotionStyle(style) {
    if (PROFILES[style]) state.motionStyle = style;
  },
  setCalibration(armSpreadDeg, zoom, offsetY, motionScale) {
    state.calibration.armSpreadDeg = Number(armSpreadDeg) || 0;
    state.calibration.zoom = Number(zoom) || 1.0;
    state.calibration.offsetY = Number(offsetY) || 0.0;
    state.calibration.motionScale = Number(motionScale) || 1.0;
    updateCameraFromCalibration();
  },
  react(emotion, speakSec, gesture) {
    state.emotion = emotion || 'neutral';
    state.emotionTimer = Math.max(3.5, Number(speakSec) || 4.0);
    state.speakingTimer = Number(speakSec) || 0;
    state.gestureType = gesture || 'nod';
    state.gestureTimer = gesture && gesture !== 'none' ? 1.4 : 0;
  },
  setPaused(paused) {
    state.isPaused = !!paused;
  }
};

// Notify Android that WebView JS engine is ready
if (window.AndroidBridge && window.AndroidBridge.onEngineReady) {
  window.AndroidBridge.onEngineReady();
}
