package com.example.rbx.engine

import android.opengl.GLES30
import android.util.Log

object ShaderCompiler {
    fun compileProgram(vertSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val err = GLES30.glGetProgramInfoLog(prog)
            Log.e("BloxShader", "Program link failed: $err")
            GLES30.glDeleteProgram(prog)
            throw IllegalStateException("Shader link error: $err")
        }
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val err = GLES30.glGetShaderInfoLog(shader)
            Log.e("BloxShader", "Shader compile failed ($type): $err")
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("Shader compile error: $err")
        }
        return shader
    }
}

class ShadowShaderProgram {
    val programId = ShaderCompiler.compileProgram(VERT, FRAG)
    val uModel = GLES30.glGetUniformLocation(programId, "uModel")
    val uLightViewProj = GLES30.glGetUniformLocation(programId, "uLightViewProj")

    fun release() = GLES30.glDeleteProgram(programId)

    companion object {
        private const val VERT = """#version 300 es
            layout(location = 0) in vec3 aPos;
            uniform mat4 uModel;
            uniform mat4 uLightViewProj;
            void main() {
                gl_Position = uLightViewProj * uModel * vec4(aPos, 1.0);
            }
        """
        private const val FRAG = """#version 300 es
            precision mediump float;
            void main() {}
        """
    }
}

class SkyShaderProgram {
    val programId = ShaderCompiler.compileProgram(VERT, FRAG)
    val uViewProjNoTrans = GLES30.glGetUniformLocation(programId, "uViewProjNoTrans")
    val uSunDir = GLES30.glGetUniformLocation(programId, "uSunDir")
    val uClockTime = GLES30.glGetUniformLocation(programId, "uClockTime")
    val uFogColor = GLES30.glGetUniformLocation(programId, "uFogColor")
    val uHasSkybox = GLES30.glGetUniformLocation(programId, "uHasSkybox")
    val uSkybox = GLES30.glGetUniformLocation(programId, "uSkybox")
    val uAtmoDensity = GLES30.glGetUniformLocation(programId, "uAtmoDensity")
    val uAtmoHaze = GLES30.glGetUniformLocation(programId, "uAtmoHaze")
    val uAtmoGlare = GLES30.glGetUniformLocation(programId, "uAtmoGlare")
    val uAtmoColor = GLES30.glGetUniformLocation(programId, "uAtmoColor")
    val uAtmoDecay = GLES30.glGetUniformLocation(programId, "uAtmoDecay")
    val uSunRaysIntensity = GLES30.glGetUniformLocation(programId, "uSunRaysIntensity")
    val uSunRaysSpread = GLES30.glGetUniformLocation(programId, "uSunRaysSpread")

    fun release() = GLES30.glDeleteProgram(programId)

    companion object {
        private const val VERT = """#version 300 es
            layout(location = 0) in vec3 aPos;
            uniform mat4 uViewProjNoTrans;
            out vec3 vDir;
            void main() {
                vDir = normalize(aPos);
                vec4 clip = uViewProjNoTrans * vec4(aPos * 900.0, 1.0);
                gl_Position = clip.xyww;
            }
        """
        private const val FRAG = """#version 300 es
            precision highp float;
            in vec3 vDir;
            uniform vec3 uSunDir;
            uniform float uClockTime;
            uniform vec3 uFogColor;
            uniform int uHasSkybox;
            uniform samplerCube uSkybox;
            uniform float uAtmoDensity;
            uniform float uAtmoHaze;
            uniform float uAtmoGlare;
            uniform vec3 uAtmoColor;
            uniform vec3 uAtmoDecay;
            uniform float uSunRaysIntensity;
            uniform float uSunRaysSpread;
            out vec4 fragColor;

            float hash3(vec3 p) {
                p = fract(p * vec3(443.897, 441.423, 437.195));
                p += dot(p, p.yzx + 19.19);
                return fract((p.x + p.y) * p.z);
            }

            void main() {
                vec3 dir = normalize(vDir);
                vec3 sun = normalize(uSunDir);
                float sunElev = sun.y;
                float dayFactor = smoothstep(-0.18, 0.25, sunElev);
                float twilight = smoothstep(0.35, 0.0, abs(sunElev)) * smoothstep(-0.25, 0.08, sunElev);

                vec3 sky;
                vec3 dayHorizon = vec3(0.64, 0.80, 0.96);
                vec3 nightHorizon = vec3(0.06, 0.09, 0.17);
                vec3 horizon = mix(nightHorizon, dayHorizon, dayFactor);
                horizon = mix(horizon, vec3(0.95, 0.48, 0.24), twilight * 0.65);

                if (uHasSkybox == 1) {
                    sky = texture(uSkybox, dir).rgb;
                } else {
                    vec3 dayZenith = vec3(0.18, 0.45, 0.85);
                    vec3 nightZenith = vec3(0.02, 0.03, 0.08);
                    vec3 zenith = mix(nightZenith, dayZenith, dayFactor);

                    float h = clamp(dir.y, 0.0, 1.0);
                    sky = mix(horizon, zenith, pow(h, 0.55));
                    if (dir.y < 0.0) {
                        sky = mix(horizon, horizon * 0.45, clamp(-dir.y * 2.5, 0.0, 1.0));
                    }

                    // Moon & crisp procedural stars at night
                    vec3 moonDir = -sun;
                    float moonDot = max(dot(dir, moonDir), 0.0);
                    float moonDisc = smoothstep(0.9988, 0.9994, moonDot) * (1.0 - dayFactor);
                    sky += vec3(0.82, 0.88, 1.0) * moonDisc * 1.1;

                    if (dayFactor < 0.6 && dir.y > 0.02) {
                        vec3 starCell = floor(dir * 260.0);
                        float rnd = hash3(starCell);
                        if (rnd > 0.9935) {
                            float starIntensity = (1.0 - dayFactor) * smoothstep(0.02, 0.25, dir.y);
                            sky += vec3(0.85, 0.92, 1.0) * starIntensity * ((rnd - 0.9935) * 140.0);
                        }
                    }
                }

                // Sun disc, Atmosphere Glare & SunRaysEffect shafts
                float sunDot = max(dot(dir, sun), 0.0);
                float sunDisc = smoothstep(0.9985, 0.9994, sunDot);
                float glarePow = mix(18.0, 6.0, clamp(uAtmoGlare * 0.2 + uSunRaysSpread * 0.6, 0.0, 1.0));
                float sunGlow = pow(sunDot, 24.0) * (0.45 + uAtmoGlare * 0.14) + pow(sunDot, glarePow) * (0.12 + uSunRaysIntensity * 0.45);
                if (uSunRaysIntensity > 0.01) {
                    float rayAngle = atan(dir.y - sun.y, dir.x - sun.x + 0.0001);
                    float shafts = 0.65 + 0.35 * sin(rayAngle * 14.0 + uClockTime);
                    sunGlow += pow(sunDot, mix(14.0, 3.5, uSunRaysSpread)) * shafts * uSunRaysIntensity * 0.55;
                }
                vec3 sunTint = mix(vec3(1.0, 0.55, 0.25), vec3(1.0, 0.97, 0.88), clamp(sunElev * 3.0, 0.0, 1.0));
                sky += sunTint * (sunDisc * 2.2 + sunGlow * max(max(dayFactor, twilight), 0.25));

                // Atmosphere horizon haze & decay scatter
                float horizonHaze = smoothstep(0.24 + uAtmoHaze * 0.06, -0.06, dir.y);
                vec3 atmoHorizonCol = mix(horizon, uAtmoColor, clamp(uAtmoDensity * 1.4, 0.0, 0.85));
                atmoHorizonCol = mix(atmoHorizonCol, uAtmoDecay, twilight * 0.55);
                float hazeStrength = clamp(0.32 + uAtmoDensity * 0.55 + uAtmoHaze * 0.12, 0.0, 0.92);
                sky = mix(sky, mix(atmoHorizonCol, uFogColor, 0.22), horizonHaze * hazeStrength);

                fragColor = vec4(sky, 1.0);
            }
        """
    }
}

class BeamTrailShaderProgram {
    val programId = ShaderCompiler.compileProgram(VERT, FRAG)
    val uViewProj = GLES30.glGetUniformLocation(programId, "uViewProj")
    val uColor = GLES30.glGetUniformLocation(programId, "uColor")
    val uAlpha = GLES30.glGetUniformLocation(programId, "uAlpha")
    val uLightEmission = GLES30.glGetUniformLocation(programId, "uLightEmission")
    val uTexOffset = GLES30.glGetUniformLocation(programId, "uTexOffset")
    val uHasTexture = GLES30.glGetUniformLocation(programId, "uHasTexture")
    val uAlbedoTex = GLES30.glGetUniformLocation(programId, "uAlbedoTex")

    fun release() = GLES30.glDeleteProgram(programId)

    companion object {
        private const val VERT = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec2 aUv;
            uniform mat4 uViewProj;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = uViewProj * vec4(aPos, 1.0);
            }
        """
        private const val FRAG = """#version 300 es
            precision mediump float;
            in vec2 vUv;
            uniform vec3 uColor;
            uniform float uAlpha;
            uniform float uLightEmission;
            uniform float uTexOffset;
            uniform int uHasTexture;
            uniform sampler2D uAlbedoTex;
            out vec4 fragColor;
            void main() {
                vec2 uv = vec2(fract(vUv.x - uTexOffset), vUv.y);
                vec3 col = uColor * (1.0 + uLightEmission * 0.65);
                float a = uAlpha;
                if (uHasTexture == 1) {
                    vec4 texel = texture(uAlbedoTex, uv);
                    col *= texel.rgb;
                    a *= texel.a;
                } else {
                    float edgeFade = smoothstep(0.0, 0.18, uv.y) * smoothstep(1.0, 0.82, uv.y);
                    a *= (0.45 + 0.55 * edgeFade);
                }
                if (a < 0.01) discard;
                fragColor = vec4(col, a);
            }
        """
    }
}

class ParticleShaderProgram {
    val programId = ShaderCompiler.compileProgram(VERT, FRAG)
    val uViewProj = GLES30.glGetUniformLocation(programId, "uViewProj")
    val uCamRight = GLES30.glGetUniformLocation(programId, "uCamRight")
    val uCamUp = GLES30.glGetUniformLocation(programId, "uCamUp")
    val uCenter = GLES30.glGetUniformLocation(programId, "uCenter")
    val uSize = GLES30.glGetUniformLocation(programId, "uSize")
    val uColor = GLES30.glGetUniformLocation(programId, "uColor")
    val uAlpha = GLES30.glGetUniformLocation(programId, "uAlpha")

    fun release() = GLES30.glDeleteProgram(programId)

    companion object {
        private const val VERT = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 2) in vec2 aUv;
            uniform mat4 uViewProj;
            uniform vec3 uCamRight;
            uniform vec3 uCamUp;
            uniform vec3 uCenter;
            uniform float uSize;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                vec3 worldPos = uCenter + uCamRight * (aPos.x * uSize) + uCamUp * (aPos.y * uSize);
                gl_Position = uViewProj * vec4(worldPos, 1.0);
            }
        """
        private const val FRAG = """#version 300 es
            precision mediump float;
            in vec2 vUv;
            uniform vec3 uColor;
            uniform float uAlpha;
            out vec4 fragColor;
            void main() {
                float r = length(vUv - 0.5) * 2.0;
                if (r > 1.0) discard;
                float glow = smoothstep(1.0, 0.08, r);
                float core = smoothstep(0.55, 0.0, r);
                fragColor = vec4(uColor * (1.0 + core * 0.45), glow * uAlpha);
            }
        """
    }
}

class WireframeShaderProgram {
    val programId = ShaderCompiler.compileProgram(VERT, FRAG)
    val uModel = GLES30.glGetUniformLocation(programId, "uModel")
    val uViewProj = GLES30.glGetUniformLocation(programId, "uViewProj")
    val uColor = GLES30.glGetUniformLocation(programId, "uColor")

    fun release() = GLES30.glDeleteProgram(programId)

    companion object {
        private const val VERT = """#version 300 es
            layout(location = 0) in vec3 aPos;
            uniform mat4 uModel;
            uniform mat4 uViewProj;
            void main() {
                gl_Position = uViewProj * uModel * vec4(aPos, 1.0);
            }
        """
        private const val FRAG = """#version 300 es
            precision mediump float;
            uniform vec4 uColor;
            out vec4 fragColor;
            void main() {
                fragColor = uColor;
            }
        """
    }
}

class WorldShaderProgram {
    val programId = ShaderCompiler.compileProgram(VERT, FRAG)

    val uModel = GLES30.glGetUniformLocation(programId, "uModel")
    val uViewProj = GLES30.glGetUniformLocation(programId, "uViewProj")
    val uLightViewProj = GLES30.glGetUniformLocation(programId, "uLightViewProj")
    val uPartSize = GLES30.glGetUniformLocation(programId, "uPartSize")
    val uBaseColor = GLES30.glGetUniformLocation(programId, "uBaseColor")
    val uAlpha = GLES30.glGetUniformLocation(programId, "uAlpha")
    val uReflectance = GLES30.glGetUniformLocation(programId, "uReflectance")
    val uMaterialId = GLES30.glGetUniformLocation(programId, "uMaterialId")
    val uTopSurface = GLES30.glGetUniformLocation(programId, "uTopSurface")
    val uBottomSurface = GLES30.glGetUniformLocation(programId, "uBottomSurface")
    val uSpecialFlag = GLES30.glGetUniformLocation(programId, "uSpecialFlag") // 1=Spawn, 2=AvatarHeadFace
    val uIsSelected = GLES30.glGetUniformLocation(programId, "uIsSelected")
    val uTime = GLES30.glGetUniformLocation(programId, "uTime")
    val uCameraPos = GLES30.glGetUniformLocation(programId, "uCameraPos")
    val uSunDir = GLES30.glGetUniformLocation(programId, "uSunDir")
    val uSunColor = GLES30.glGetUniformLocation(programId, "uSunColor")
    val uAmbientColor = GLES30.glGetUniformLocation(programId, "uAmbientColor")
    val uOutdoorAmbient = GLES30.glGetUniformLocation(programId, "uOutdoorAmbient")
    val uFogColor = GLES30.glGetUniformLocation(programId, "uFogColor")
    val uFogStart = GLES30.glGetUniformLocation(programId, "uFogStart")
    val uFogEnd = GLES30.glGetUniformLocation(programId, "uFogEnd")
    val uShadowEnabled = GLES30.glGetUniformLocation(programId, "uShadowEnabled")
    val uStudsEnabled = GLES30.glGetUniformLocation(programId, "uStudsEnabled")
    val uShadowMap = GLES30.glGetUniformLocation(programId, "uShadowMap")
    val uHasTexture = GLES30.glGetUniformLocation(programId, "uHasTexture")
    val uAlbedoTex = GLES30.glGetUniformLocation(programId, "uAlbedoTex")
    val uHasNormalMap = GLES30.glGetUniformLocation(programId, "uHasNormalMap")
    val uNormalTex = GLES30.glGetUniformLocation(programId, "uNormalTex")
    val uHasRoughnessMap = GLES30.glGetUniformLocation(programId, "uHasRoughnessMap")
    val uRoughnessTex = GLES30.glGetUniformLocation(programId, "uRoughnessTex")
    val uHasMetalnessMap = GLES30.glGetUniformLocation(programId, "uHasMetalnessMap")
    val uMetalnessTex = GLES30.glGetUniformLocation(programId, "uMetalnessTex")
    val uLightCount = GLES30.glGetUniformLocation(programId, "uLightCount")
    val uLightPosRange = GLES30.glGetUniformLocation(programId, "uLightPosRange")
    val uLightColorBright = GLES30.glGetUniformLocation(programId, "uLightColorBright")
    val uLightDirCone = GLES30.glGetUniformLocation(programId, "uLightDirCone")
    val uTintColor = GLES30.glGetUniformLocation(programId, "uTintColor")
    val uSaturation = GLES30.glGetUniformLocation(programId, "uSaturation")
    val uContrast = GLES30.glGetUniformLocation(programId, "uContrast")
    val uColorBrightness = GLES30.glGetUniformLocation(programId, "uColorBrightness")
    val uBloomIntensity = GLES30.glGetUniformLocation(programId, "uBloomIntensity")
    val uAtmoDensity = GLES30.glGetUniformLocation(programId, "uAtmoDensity")
    val uAtmoColor = GLES30.glGetUniformLocation(programId, "uAtmoColor")
    val uAtmoDecay = GLES30.glGetUniformLocation(programId, "uAtmoDecay")
    val uAtmoHaze = GLES30.glGetUniformLocation(programId, "uAtmoHaze")
    val uSunRaysIntensity = GLES30.glGetUniformLocation(programId, "uSunRaysIntensity")
    val uSunRaysSpread = GLES30.glGetUniformLocation(programId, "uSunRaysSpread")
    val uBlurSize = GLES30.glGetUniformLocation(programId, "uBlurSize")
    val uHighlightFillColor = GLES30.glGetUniformLocation(programId, "uHighlightFillColor")
    val uHighlightOutlineColor = GLES30.glGetUniformLocation(programId, "uHighlightOutlineColor")
    val uHighlightFillAlpha = GLES30.glGetUniformLocation(programId, "uHighlightFillAlpha")
    val uHighlightOutlineAlpha = GLES30.glGetUniformLocation(programId, "uHighlightOutlineAlpha")

    fun release() = GLES30.glDeleteProgram(programId)

    companion object {
        private const val VERT = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aNormal;
            layout(location = 2) in vec2 aUv;
            layout(location = 3) in float aFaceFlag;

            uniform mat4 uModel;
            uniform mat4 uViewProj;
            uniform mat4 uLightViewProj;

            out vec3 vWorldPos;
            out vec3 vWorldNormal;
            out vec3 vLocalPos;
            out vec2 vUv;
            out float vFaceFlag;
            out vec4 vShadowCoord;

            void main() {
                vec4 worldPos = uModel * vec4(aPos, 1.0);
                vWorldPos = worldPos.xyz;
                vWorldNormal = normalize(mat3(uModel) * aNormal);
                vLocalPos = aPos;
                vUv = aUv;
                vFaceFlag = aFaceFlag;
                vShadowCoord = uLightViewProj * worldPos;
                gl_Position = uViewProj * worldPos;
            }
        """

        private const val FRAG = """#version 300 es
            precision highp float;

            in vec3 vWorldPos;
            in vec3 vWorldNormal;
            in vec3 vLocalPos;
            in vec2 vUv;
            in float vFaceFlag;
            in vec4 vShadowCoord;

            uniform vec3 uPartSize;
            uniform vec3 uBaseColor;
            uniform float uAlpha;
            uniform float uReflectance;
            uniform int uMaterialId;
            uniform int uTopSurface;
            uniform int uBottomSurface;
            uniform int uSpecialFlag;
            uniform int uIsSelected;
            uniform float uTime;
            uniform vec3 uCameraPos;
            uniform vec3 uSunDir;
            uniform vec3 uSunColor;
            uniform vec3 uAmbientColor;
            uniform vec3 uOutdoorAmbient;
            uniform vec3 uFogColor;
            uniform float uFogStart;
            uniform float uFogEnd;
            uniform int uShadowEnabled;
            uniform int uStudsEnabled;
            uniform sampler2D uShadowMap;
            uniform int uHasTexture;
            uniform sampler2D uAlbedoTex;
            uniform int uHasNormalMap;
            uniform sampler2D uNormalTex;
            uniform int uHasRoughnessMap;
            uniform sampler2D uRoughnessTex;
            uniform int uHasMetalnessMap;
            uniform sampler2D uMetalnessTex;
            uniform int uLightCount;
            uniform vec4 uLightPosRange[8];
            uniform vec4 uLightColorBright[8];
            uniform vec4 uLightDirCone[8];
            uniform vec3 uTintColor;
            uniform float uSaturation;
            uniform float uContrast;
            uniform float uColorBrightness;
            uniform float uBloomIntensity;
            uniform float uAtmoDensity;
            uniform vec3 uAtmoColor;
            uniform vec3 uAtmoDecay;
            uniform float uAtmoHaze;
            uniform float uSunRaysIntensity;
            uniform float uSunRaysSpread;
            uniform float uBlurSize;
            uniform vec3 uHighlightFillColor;
            uniform vec3 uHighlightOutlineColor;
            uniform float uHighlightFillAlpha;
            uniform float uHighlightOutlineAlpha;

            out vec4 fragColor;

            float hash2(vec2 p) {
                p = fract(p * vec2(123.34, 456.21));
                p += dot(p, p + 45.32);
                return fract(p.x * p.y);
            }

            float noise2(vec2 p) {
                vec2 i = floor(p);
                vec2 f = fract(p);
                f = f * f * (3.0 - 2.0 * f);
                float a = hash2(i);
                float b = hash2(i + vec2(1.0, 0.0));
                float c = hash2(i + vec2(0.0, 1.0));
                float d = hash2(i + vec2(1.0, 1.0));
                return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
            }

            float fbm(vec2 p) {
                float v = 0.0;
                float a = 0.5;
                for (int i = 0; i < 3; i++) {
                    v += a * noise2(p);
                    p *= 2.03;
                    a *= 0.5;
                }
                return v;
            }

            float computeShadow(vec3 N, vec3 L) {
                if (uShadowEnabled == 0) return 1.0;
                vec3 proj = vShadowCoord.xyz / max(vShadowCoord.w, 0.0001);
                proj = proj * 0.5 + 0.5;
                if (proj.x < 0.0 || proj.x > 1.0 || proj.y < 0.0 || proj.y > 1.0 || proj.z > 1.0) {
                    return 1.0;
                }
                float bias = max(0.0028 * (1.0 - max(dot(N, L), 0.0)), 0.0006);
                vec2 texel = vec2(1.0 / 1024.0);
                float shadow = 0.0;
                for (int x = -1; x <= 1; x++) {
                    for (int y = -1; y <= 1; y++) {
                        float d = texture(uShadowMap, proj.xy + vec2(float(x), float(y)) * texel).r;
                        shadow += (proj.z - bias > d) ? 0.0 : 1.0;
                    }
                }
                return shadow / 9.0;
            }

            mat3 cotangentFrame(vec3 N, vec3 p, vec2 uv) {
                vec3 dp1 = dFdx(p);
                vec3 dp2 = dFdy(p);
                vec2 duv1 = dFdx(uv);
                vec2 duv2 = dFdy(uv);
                vec3 dp2perp = cross(dp2, N);
                vec3 dp1perp = cross(N, dp1);
                vec3 T = dp2perp * duv1.x + dp1perp * duv2.x;
                vec3 B = dp2perp * duv1.y + dp1perp * duv2.y;
                float invmax = inversesqrt(max(dot(T, T), dot(B, B)) + 1e-6);
                return mat3(T * invmax, B * invmax, N);
            }

            void main() {
                vec3 N = normalize(vWorldNormal);
                vec3 V = normalize(uCameraPos - vWorldPos);
                vec3 L = normalize(uSunDir);

                vec3 albedo = uBaseColor;
                if (uHasTexture == 1) {
                    vec4 texel = texture(uAlbedoTex, vUv);
                    albedo = mix(albedo, texel.rgb, texel.a);
                }
                if (uHasNormalMap == 1) {
                    vec3 mapN = texture(uNormalTex, vUv).xyz * 2.0 - 1.0;
                    mat3 tbn = cotangentFrame(N, -V, vUv);
                    N = normalize(tbn * mapN);
                }
                float specStrength = 0.25;
                float shininess = 32.0;
                float pbrMetallic = 0.0;
                float alpha = uAlpha;

                // Scaled local coordinates in Roblox studs
                vec3 studPos = vLocalPos * uPartSize;
                vec2 triUv = (abs(N.y) > 0.6) ? studPos.xz : ((abs(N.x) > 0.6) ? studPos.zy : studPos.xy);

                // Procedural 1:1 Roblox Material appearance
                if (uMaterialId == 1) { // SmoothPlastic
                    specStrength = 0.35;
                    shininess = 48.0;
                } else if (uMaterialId == 2 || uMaterialId == 3) { // Wood / WoodPlanks
                    float grain = fbm(vec2(triUv.x * 1.4, triUv.y * 6.0));
                    albedo *= (0.82 + 0.28 * grain);
                    if (uMaterialId == 3) {
                        float seam = smoothstep(0.03, 0.07, abs(fract(triUv.y * 0.75) - 0.5));
                        albedo *= mix(0.65, 1.0, seam);
                    }
                    specStrength = 0.12;
                } else if (uMaterialId == 4 || uMaterialId == 7) { // Marble / Granite
                    float vein = abs(sin(triUv.x * 1.1 + fbm(triUv * 1.5) * 4.5));
                    albedo = mix(albedo * 0.72, albedo * 1.12, smoothstep(0.1, 0.85, vein));
                    specStrength = 0.45;
                    shininess = 64.0;
                } else if (uMaterialId == 5 || uMaterialId == 6 || uMaterialId == 9 || uMaterialId == 10) { // Slate / Concrete / Cobblestone
                    float grit = fbm(triUv * 2.5);
                    albedo *= (0.80 + 0.30 * grit);
                    if (uMaterialId == 10) {
                        vec2 cell = fract(triUv * 0.8);
                        float border = smoothstep(0.05, 0.1, min(min(cell.x, 1.0 - cell.x), min(cell.y, 1.0 - cell.y)));
                        albedo *= mix(0.62, 1.0, border);
                    }
                    specStrength = 0.08;
                } else if (uMaterialId == 8) { // Brick
                    vec2 bUv = triUv * vec2(0.5, 1.0);
                    float row = floor(bUv.y);
                    bUv.x += mod(row, 2.0) * 0.5;
                    vec2 f = fract(bUv);
                    float mortar = smoothstep(0.04, 0.08, min(min(f.x, 1.0 - f.x), min(f.y, 1.0 - f.y)));
                    albedo = mix(albedo * 0.45 + vec3(0.18), albedo * (0.9 + 0.2 * hash2(floor(bUv))), mortar);
                    specStrength = 0.10;
                } else if (uMaterialId == 11 || uMaterialId == 12 || uMaterialId == 13 || uMaterialId == 14) { // Metal / DiamondPlate / Foil
                    specStrength = 0.85;
                    shininess = 96.0;
                    if (uMaterialId == 12) {
                        vec2 d = abs(fract(triUv * 1.5) - 0.5);
                        float bump = smoothstep(0.28, 0.12, max(d.x, d.y));
                        albedo *= (0.88 + 0.24 * bump);
                    } else if (uMaterialId == 11) {
                        float rust = fbm(triUv * 1.8);
                        albedo = mix(albedo, vec3(0.45, 0.24, 0.12), smoothstep(0.55, 0.85, rust) * 0.55);
                        specStrength = 0.45;
                    }
                } else if (uMaterialId == 15) { // Grass
                    float g = fbm(triUv * 3.5);
                    albedo *= (0.78 + 0.34 * g);
                    specStrength = 0.05;
                } else if (uMaterialId == 16) { // Sand
                    float s = fbm(triUv * 4.5);
                    albedo *= (0.88 + 0.22 * s);
                    specStrength = 0.12;
                } else if (uMaterialId == 17) { // Fabric
                    float weave = sin(triUv.x * 18.0) * sin(triUv.y * 18.0);
                    albedo *= (0.90 + 0.10 * weave);
                    specStrength = 0.04;
                } else if (uMaterialId == 18 || uMaterialId == 19) { // Ice / Glass
                    specStrength = 1.0;
                    shininess = 128.0;
                    float fresnel = pow(1.0 - max(dot(N, V), 0.0), 3.0);
                    albedo = mix(albedo, vec3(0.85, 0.94, 1.0), fresnel * 0.5);
                    if (uMaterialId == 19) {
                        alpha = clamp(max(alpha, 0.22) + fresnel * 0.35, 0.0, 1.0);
                    }
                } else if (uMaterialId == 20) { // ForceField
                    float fresnel = pow(1.0 - max(dot(N, V), 0.0), 2.0);
                    float grid = abs(sin(triUv.x * 3.2 + uTime * 2.0) * sin(triUv.y * 3.2 - uTime * 1.6));
                    float pulse = 0.45 + 0.55 * fresnel + 0.35 * smoothstep(0.65, 0.98, grid);
                    vec3 ffColor = albedo * (1.2 + pulse);
                    fragColor = vec4(ffColor, clamp(0.28 + fresnel * 0.55, 0.15, 0.9));
                    return;
                } else if (uMaterialId == 21) { // Neon (self-illuminated glow)
                    float core = 0.95 + 0.25 * max(dot(N, V), 0.0);
                    vec3 neonCol = albedo * core * 1.35;
                    float dist = length(uCameraPos - vWorldPos);
                    float fogF = clamp((dist - uFogStart) / max(uFogEnd - uFogStart, 1.0), 0.0, 1.0);
                    fragColor = vec4(mix(neonCol, uFogColor, fogF * 0.5), alpha);
                    return;
                } else if (uMaterialId == 22) { // Water
                    float wave1 = sin(vWorldPos.x * 1.3 + uTime * 2.2) * cos(vWorldPos.z * 1.1 - uTime * 1.7);
                    float wave2 = sin((vWorldPos.x + vWorldPos.z) * 2.4 - uTime * 3.1);
                    N = normalize(N + vec3(wave1 * 0.12, 0.0, wave2 * 0.12));
                    specStrength = 1.1;
                    shininess = 110.0;
                    albedo = mix(albedo, vec3(0.18, 0.55, 0.85), 0.35 + 0.15 * wave1);
                }

                // Classic 1:1 Roblox Studs & Inlets on Top/Bottom faces
                if (uStudsEnabled == 1 && uMaterialId == 0) {
                    int fFlag = int(vFaceFlag + 0.5);
                    if ((fFlag == 1 && (uTopSurface == 3 || uTopSurface == 5)) ||
                        (fFlag == 2 && (uBottomSurface == 4 || uBottomSurface == 5))) {
                        vec2 studCell = fract(studPos.xz) - 0.5;
                        float r = length(studCell);
                        float ring = smoothstep(0.32, 0.27, r) - smoothstep(0.24, 0.19, r);
                        float cap = smoothstep(0.25, 0.20, r);
                        if (fFlag == 1) {
                            albedo = mix(albedo, albedo * 1.14 + vec3(0.03), cap * 0.65);
                            albedo = mix(albedo, albedo * 0.72, ring * 0.75);
                        } else {
                            albedo = mix(albedo, albedo * 0.78, cap * 0.6);
                        }
                    }
                }

                // SpawnLocation circular target decal on top face
                if (uSpecialFlag == 1 && int(vFaceFlag + 0.5) == 1) {
                    vec2 sp = vUv - 0.5;
                    float distCenter = length(sp);
                    float outerRing = smoothstep(0.38, 0.36, distCenter) - smoothstep(0.30, 0.28, distCenter);
                    float innerDot = smoothstep(0.16, 0.14, distCenter);
                    float starMask = clamp(outerRing + innerDot, 0.0, 1.0);
                    albedo = mix(albedo, vec3(0.95, 0.97, 1.0), starMask * 0.92);
                }

                // Classic Roblox R6 Avatar Smile Face on Head Front (-Z face)
                if (uSpecialFlag == 2 && int(vFaceFlag + 0.5) == 3) {
                    vec2 fp = vUv;
                    float leftEye = smoothstep(0.075, 0.05, length((fp - vec2(0.33, 0.62)) * vec2(1.0, 0.72)));
                    float rightEye = smoothstep(0.075, 0.05, length((fp - vec2(0.67, 0.62)) * vec2(1.0, 0.72)));
                    vec2 sm = fp - vec2(0.5, 0.44);
                    float smileR = length(sm);
                    float smileArc = (sm.y < -0.02) ? (smoothstep(0.23, 0.20, smileR) - smoothstep(0.17, 0.14, smileR)) : 0.0;
                    float faceInk = clamp(leftEye + rightEye + smileArc, 0.0, 1.0);
                    albedo = mix(albedo, vec3(0.08, 0.09, 0.11), faceInk);
                }

                // PBR SurfaceAppearance Roughness & Metalness modulation
                if (uHasRoughnessMap == 1) {
                    float r = clamp(texture(uRoughnessTex, vUv).g, 0.04, 1.0);
                    shininess = mix(140.0, 8.0, r);
                    specStrength = mix(0.9, 0.12, r);
                }
                if (uHasMetalnessMap == 1) {
                    pbrMetallic = clamp(texture(uMetalnessTex, vUv).b, 0.0, 1.0);
                    specStrength = mix(specStrength, 1.15, pbrMetallic);
                }

                // Hemisphere ambient + Directional Sun + PCF Shadows
                float hemi = N.y * 0.5 + 0.5;
                vec3 ambient = mix(uAmbientColor, uOutdoorAmbient, hemi) * 0.78;
                float nDotL = max(dot(N, L), 0.0);
                float shadow = computeShadow(N, L);
                vec3 sunDiffuse = uSunColor * nDotL * shadow * (1.0 - pbrMetallic * 0.45);

                vec3 H = normalize(L + V);
                vec3 specTint = mix(vec3(1.0), albedo, pbrMetallic);
                float spec = pow(max(dot(N, H), 0.0), shininess) * specStrength * shadow * step(0.01, nDotL);

                // Dynamic Point / Spot / Surface Lights with directional cone attenuation
                vec3 dynLight = vec3(0.0);
                for (int i = 0; i < 8; i++) {
                    if (i >= uLightCount) break;
                    vec4 pr = uLightPosRange[i];
                    vec4 cb = uLightColorBright[i];
                    vec4 dc = uLightDirCone[i];
                    vec3 toLight = pr.xyz - vWorldPos;
                    float d = length(toLight);
                    if (d < pr.w) {
                        vec3 lDir = toLight / max(d, 0.001);
                        float atten = pow(1.0 - (d / pr.w), 1.6) * cb.w;
                        if (dc.w > -0.95) {
                            float spotDot = dot(-lDir, normalize(dc.xyz));
                            atten *= smoothstep(dc.w, min(dc.w + 0.14, 0.999), spotDot);
                        }
                        float lDiff = max(dot(N, lDir), 0.0);
                        dynLight += cb.rgb * (lDiff * 0.85 + 0.15) * atten;
                    }
                }

                vec3 lit = albedo * (ambient + sunDiffuse + dynLight) + uSunColor * specTint * spec;

                // Sky Reflectance
                if (uReflectance > 0.01) {
                    vec3 R = reflect(-V, N);
                    vec3 skyRefl = mix(vec3(0.55, 0.72, 0.92), vec3(0.22, 0.45, 0.82), clamp(R.y, 0.0, 1.0));
                    lit = mix(lit, skyRefl, uReflectance * 0.65);
                }

                // Highlight Fill & Rim Outline
                if (uHighlightFillAlpha > 0.001 || uHighlightOutlineAlpha > 0.001) {
                    float rim = smoothstep(0.45, 0.88, 1.0 - abs(dot(N, V)));
                    lit = mix(lit, uHighlightFillColor, uHighlightFillAlpha * 0.55);
                    lit = mix(lit, uHighlightOutlineColor * 1.15, rim * uHighlightOutlineAlpha * 0.9);
                }

                // Studio Inspector Selection Tint
                if (uIsSelected == 1) {
                    lit = mix(lit, vec3(0.18, 0.50, 0.98), 0.22 + 0.08 * sin(uTime * 5.0));
                }

                // Distance Fog + Atmosphere aerial scattering
                float camDist = length(uCameraPos - vWorldPos);
                float fogFactor = clamp((camDist - uFogStart) / max(uFogEnd - uFogStart, 1.0), 0.0, 1.0);
                lit = mix(lit, uFogColor, fogFactor);
                if (uAtmoDensity > 0.005) {
                    float atmoF = 1.0 - exp(-camDist * (uAtmoDensity * 0.005 + uAtmoHaze * 0.0012));
                    vec3 atmoFog = mix(uAtmoColor, uAtmoDecay, 0.25);
                    lit = mix(lit, atmoFog, clamp(atmoF, 0.0, 0.82));
                }

                // SunRays forward scatter + BlurEffect atmospheric softness
                if (uSunRaysIntensity > 0.01) {
                    float sunView = max(dot(-V, L), 0.0);
                    float rayGlow = pow(sunView, mix(14.0, 3.0, uSunRaysSpread)) * uSunRaysIntensity * clamp(camDist / 120.0, 0.0, 0.75);
                    lit += uSunColor * rayGlow * 0.38;
                }
                if (uBlurSize > 0.5) {
                    float blurF = clamp((uBlurSize / 32.0) * smoothstep(20.0, 160.0, camDist), 0.0, 0.45);
                    lit = mix(lit, mix(uFogColor, vec3(dot(lit, vec3(0.2126, 0.7152, 0.0722))), 0.35), blurF);
                }

                // Post-FX: ColorCorrectionEffect & BloomEffect
                vec3 graded = lit * uTintColor + uColorBrightness * 0.35;
                float luma = dot(graded, vec3(0.2126, 0.7152, 0.0722));
                graded = mix(vec3(luma), graded, 1.0 + uSaturation);
                graded = (graded - 0.5) * (1.0 + uContrast * 0.8) + 0.5;
                if (uBloomIntensity > 0.01) {
                    float bloomMask = smoothstep(0.72, 1.35, luma);
                    graded += graded * bloomMask * (uBloomIntensity * 0.55);
                }
                lit = clamp(graded, 0.0, 2.0);

                fragColor = vec4(lit, alpha);
            }
        """
    }
}
