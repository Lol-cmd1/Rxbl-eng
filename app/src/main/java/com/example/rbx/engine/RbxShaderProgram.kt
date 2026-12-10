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
    val uTime = GLES30.glGetUniformLocation(programId, "uTime")
    val uCloudsEnabled = GLES30.glGetUniformLocation(programId, "uCloudsEnabled")
    val uCloudsCover = GLES30.glGetUniformLocation(programId, "uCloudsCover")
    val uCloudsDensity = GLES30.glGetUniformLocation(programId, "uCloudsDensity")
    val uCloudsColor = GLES30.glGetUniformLocation(programId, "uCloudsColor")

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
            precision highp int;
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
            uniform float uTime;
            uniform int uCloudsEnabled;
            uniform float uCloudsCover;
            uniform float uCloudsDensity;
            uniform vec3 uCloudsColor;
            out vec4 fragColor;

            float hash3(vec3 p) {
                p = fract(p * vec3(443.897, 441.423, 437.195));
                p += dot(p, p.yzx + 19.19);
                return fract((p.x + p.y) * p.z);
            }

            float cloudHash(vec2 p) {
                return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
            }

            float cloudNoise(vec2 p) {
                vec2 i = floor(p);
                vec2 f = fract(p);
                vec2 u = f * f * (3.0 - 2.0 * f);
                float a = cloudHash(i);
                float b = cloudHash(i + vec2(1.0, 0.0));
                float c = cloudHash(i + vec2(0.0, 1.0));
                float d = cloudHash(i + vec2(1.0, 1.0));
                return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
            }

            float cloudFbm(vec2 p) {
                float v = 0.0;
                float amp = 0.5;
                for (int i = 0; i < 4; i++) {
                    v += amp * cloudNoise(p);
                    p = p * 2.05 + vec2(17.3, 9.2);
                    amp *= 0.5;
                }
                return v;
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

                // Procedural Roblox Clouds layer (ray-projected onto upper dome)
                if (uCloudsEnabled == 1 && dir.y > 0.015 && uCloudsCover > 0.02 && uCloudsDensity > 0.02) {
                    vec2 uv = dir.xz / (dir.y + 0.18) * 1.45 + vec2(uTime * 0.018, uTime * 0.009);
                    float baseN = cloudFbm(uv);
                    float detailN = cloudFbm(uv * 2.4 - vec2(uTime * 0.012, 0.0));
                    float shape = baseN * 0.72 + detailN * 0.28;
                    float thresh = mix(0.76, 0.26, clamp(uCloudsCover, 0.0, 1.0));
                    float alphaC = smoothstep(thresh, thresh + 0.24, shape) * clamp(uCloudsDensity, 0.0, 1.0);
                    float horizonFade = smoothstep(0.015, 0.18, dir.y);
                    alphaC *= horizonFade;

                    float silver = pow(max(dot(dir, sun), 0.0), 6.0) * 0.45;
                    vec3 dayCloud = uCloudsColor * mix(vec3(0.55, 0.62, 0.74), vec3(1.0, 0.98, 0.95), clamp(0.45 + dayFactor * 0.55, 0.0, 1.0));
                    vec3 nightCloud = uCloudsColor * vec3(0.14, 0.18, 0.28);
                    vec3 cCol = mix(nightCloud, dayCloud, max(dayFactor, twilight * 0.65));
                    cCol = mix(cCol, vec3(1.0, 0.62, 0.36), twilight * 0.48);
                    cCol += sunTint * silver * (1.0 - alphaC * 0.45);
                    sky = mix(sky, cCol, alphaC * 0.88);
                }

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

class PostFxShaderProgram {
    val programId = ShaderCompiler.compileProgram(VERT, FRAG)
    val uSceneTex = GLES30.glGetUniformLocation(programId, "uSceneTex")
    val uDepthTex = GLES30.glGetUniformLocation(programId, "uDepthTex")
    val uTexelSize = GLES30.glGetUniformLocation(programId, "uTexelSize")
    val uBloomIntensity = GLES30.glGetUniformLocation(programId, "uBloomIntensity")
    val uDofEnabled = GLES30.glGetUniformLocation(programId, "uDofEnabled")
    val uDofFocusDistance = GLES30.glGetUniformLocation(programId, "uDofFocusDistance")
    val uDofInFocusRadius = GLES30.glGetUniformLocation(programId, "uDofInFocusRadius")
    val uDofFarIntensity = GLES30.glGetUniformLocation(programId, "uDofFarIntensity")
    val uDofNearIntensity = GLES30.glGetUniformLocation(programId, "uDofNearIntensity")
    val uExposure = GLES30.glGetUniformLocation(programId, "uExposure")

    fun release() = GLES30.glDeleteProgram(programId)

    companion object {
        private const val VERT = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 2) in vec2 aUv;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos.xy * 2.0, 0.0, 1.0);
            }
        """
        private const val FRAG = """#version 300 es
            precision highp float;
            precision highp int;
            in vec2 vUv;
            uniform sampler2D uSceneTex;
            uniform sampler2D uDepthTex;
            uniform vec2 uTexelSize;
            uniform float uBloomIntensity;
            uniform int uDofEnabled;
            uniform float uDofFocusDistance;
            uniform float uDofInFocusRadius;
            uniform float uDofFarIntensity;
            uniform float uDofNearIntensity;
            uniform float uExposure;
            out vec4 fragColor;

            float linearizeDepth(float d) {
                float nearP = 0.4;
                float farP = 2200.0;
                float z = d * 2.0 - 1.0;
                return (2.0 * nearP * farP) / max(farP + nearP - z * (farP - nearP), 0.001);
            }

            void main() {
                vec3 center = texture(uSceneTex, vUv).rgb;
                vec3 accum = center;

                if (uBloomIntensity > 0.01) {
                    vec3 bloom = vec3(0.0);
                    float wSum = 0.0;
                    for (int x = -2; x <= 2; x++) {
                        for (int y = -2; y <= 2; y++) {
                            vec3 s = texture(uSceneTex, clamp(vUv + vec2(float(x), float(y)) * uTexelSize * 2.5, vec2(0.001), vec2(0.999))).rgb;
                            float l = dot(s, vec3(0.2126, 0.7152, 0.0722));
                            float mask = smoothstep(0.75, 1.45, l);
                            float w = 1.0 / (1.0 + float(x * x + y * y));
                            bloom += s * mask * w;
                            wSum += w;
                        }
                    }
                    accum += (bloom / max(wSum, 1.0)) * (uBloomIntensity * 0.85);
                }

                if (uDofEnabled == 1) {
                    float dist = linearizeDepth(texture(uDepthTex, vUv).r);
                    float diff = dist - uDofFocusDistance;
                    float coc = 0.0;
                    if (diff > uDofInFocusRadius) {
                        coc = clamp((diff - uDofInFocusRadius) / 45.0, 0.0, 1.0) * uDofFarIntensity;
                    } else if (-diff > uDofInFocusRadius * 0.5) {
                        coc = clamp((-diff - uDofInFocusRadius * 0.5) / 20.0, 0.0, 1.0) * uDofNearIntensity;
                    }
                    if (coc > 0.01) {
                        vec3 blur = vec3(0.0);
                        vec2 taps[8] = vec2[8](
                            vec2(1.0, 0.0), vec2(-1.0, 0.0), vec2(0.0, 1.0), vec2(0.0, -1.0),
                            vec2(0.707, 0.707), vec2(-0.707, 0.707), vec2(0.707, -0.707), vec2(-0.707, -0.707)
                        );
                        float rad = 1.5 + coc * 6.5;
                        for (int i = 0; i < 8; i++) {
                            blur += texture(uSceneTex, clamp(vUv + taps[i] * uTexelSize * rad, vec2(0.001), vec2(0.999))).rgb;
                        }
                        accum = mix(accum, blur / 8.0, clamp(coc * 1.15, 0.0, 0.9));
                    }
                }

                float expScale = pow(2.0, clamp(uExposure, -2.0, 2.0));
                fragColor = vec4(clamp(accum * expScale, 0.0, 1.0), 1.0);
            }
        """
    }
}

class WorldShaderProgram {
    val programId = ShaderCompiler.compileProgram(VERT, FRAG)

    val uModel = GLES30.glGetUniformLocation(programId, "uModel")
    val uViewProj = GLES30.glGetUniformLocation(programId, "uViewProj")
    val uLightViewProj = GLES30.glGetUniformLocation(programId, "uLightViewProj")
    val uInstanced = GLES30.glGetUniformLocation(programId, "uInstanced")
    val uStaticBatch = GLES30.glGetUniformLocation(programId, "uStaticBatch")
    val uUseVertexColor = GLES30.glGetUniformLocation(programId, "uUseVertexColor")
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
    val uTexScaleOffset = GLES30.glGetUniformLocation(programId, "uTexScaleOffset")
    val uDecalFace = GLES30.glGetUniformLocation(programId, "uDecalFace")
    val uHasNormalMap = GLES30.glGetUniformLocation(programId, "uHasNormalMap")
    val uNormalTex = GLES30.glGetUniformLocation(programId, "uNormalTex")
    val uHasRoughnessMap = GLES30.glGetUniformLocation(programId, "uHasRoughnessMap")
    val uRoughnessTex = GLES30.glGetUniformLocation(programId, "uRoughnessTex")
    val uHasMetalnessMap = GLES30.glGetUniformLocation(programId, "uHasMetalnessMap")
    val uMetalnessTex = GLES30.glGetUniformLocation(programId, "uMetalnessTex")
    val uSpotShadowMap = GLES30.glGetUniformLocation(programId, "uSpotShadowMap")
    val uLightShadowCount = GLES30.glGetUniformLocation(programId, "uLightShadowCount")
    val uLightShadowMatrices = GLES30.glGetUniformLocation(programId, "uLightShadowMatrices")
    val uSceneColorTex = GLES30.glGetUniformLocation(programId, "uSceneColorTex")
    val uHasSceneColor = GLES30.glGetUniformLocation(programId, "uHasSceneColor")
    val uViewportSize = GLES30.glGetUniformLocation(programId, "uViewportSize")
    val uHasLightGrid = GLES30.glGetUniformLocation(programId, "uHasLightGrid")
    val uLightTileTex = GLES30.glGetUniformLocation(programId, "uLightTileTex")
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
    val uHasEnvCube = GLES30.glGetUniformLocation(programId, "uHasEnvCube")
    val uEnvCube = GLES30.glGetUniformLocation(programId, "uEnvCube")
    val uEnvSpecularScale = GLES30.glGetUniformLocation(programId, "uEnvSpecularScale")
    val uShapeType = GLES30.glGetUniformLocation(programId, "uShapeType")
    val uUseSkinning = GLES30.glGetUniformLocation(programId, "uUseSkinning")
    val uBoneMatrices = GLES30.glGetUniformLocation(programId, "uBoneMatrices")
    val uOutlineExpand = GLES30.glGetUniformLocation(programId, "uOutlineExpand")
    val uOutlinePass = GLES30.glGetUniformLocation(programId, "uOutlinePass")

    fun release() = GLES30.glDeleteProgram(programId)

    companion object {
        private const val VERT = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aNormal;
            layout(location = 2) in vec2 aUv;
            layout(location = 3) in float aFaceFlag;
            layout(location = 4) in vec4 aInstM0;
            layout(location = 5) in vec4 aInstM1;
            layout(location = 6) in vec4 aInstM2;
            layout(location = 7) in vec4 aInstM3;
            layout(location = 8) in vec4 aInstColorAlpha;
            layout(location = 9) in vec4 aInstMatParams;
            layout(location = 10) in vec3 aVertColor;
            layout(location = 11) in vec4 aBoneIndices;
            layout(location = 12) in vec4 aBoneWeights;
            layout(location = 13) in vec3 aStaticPartSize;

            uniform mat4 uModel;
            uniform mat4 uViewProj;
            uniform mat4 uLightViewProj;
            uniform int uInstanced;
            uniform int uStaticBatch;
            uniform vec3 uPartSize;
            uniform int uUseSkinning;
            uniform mat4 uBoneMatrices[32];
            uniform float uOutlineExpand;

            out vec3 vWorldPos;
            out vec3 vWorldNormal;
            out vec3 vLocalPos;
            out vec3 vLocalNormal;
            out vec2 vUv;
            out float vFaceFlag;
            out vec4 vShadowCoord;
            out vec3 vVertColor;
            flat out vec4 vInstColorAlpha;
            flat out vec4 vInstMatParams;
            flat out vec3 vInstPartSize;

            void main() {
                mat4 modelMat = (uInstanced == 1)
                    ? mat4(aInstM0, aInstM1, aInstM2, aInstM3)
                    : uModel;
                vec3 basePos = aPos;
                vec3 baseNorm = aNormal;
                if (uUseSkinning == 1 && uInstanced == 0 && uStaticBatch == 0) {
                    int i0 = clamp(int(aBoneIndices.x + 0.5), 0, 31);
                    int i1 = clamp(int(aBoneIndices.y + 0.5), 0, 31);
                    int i2 = clamp(int(aBoneIndices.z + 0.5), 0, 31);
                    int i3 = clamp(int(aBoneIndices.w + 0.5), 0, 31);
                    mat4 skinMat = uBoneMatrices[i0] * aBoneWeights.x
                        + uBoneMatrices[i1] * aBoneWeights.y
                        + uBoneMatrices[i2] * aBoneWeights.z
                        + uBoneMatrices[i3] * aBoneWeights.w;
                    float wSum = aBoneWeights.x + aBoneWeights.y + aBoneWeights.z + aBoneWeights.w;
                    if (wSum > 0.001) {
                        basePos = (skinMat * vec4(aPos, 1.0)).xyz;
                        baseNorm = normalize(mat3(skinMat) * aNormal);
                    }
                }
                if (uOutlineExpand > 0.0001) {
                    basePos += normalize(baseNorm) * uOutlineExpand;
                }
                vec4 worldPos = modelMat * vec4(basePos, 1.0);
                vWorldPos = worldPos.xyz;
                vWorldNormal = normalize(mat3(modelMat) * baseNorm);
                vLocalPos = basePos;
                vLocalNormal = baseNorm;
                vUv = aUv;
                vFaceFlag = aFaceFlag;
                vShadowCoord = uLightViewProj * worldPos;
                vVertColor = aVertColor;
                vInstColorAlpha = aInstColorAlpha;
                vInstMatParams = aInstMatParams;
                vInstPartSize = (uStaticBatch == 1)
                    ? aStaticPartSize
                    : ((uInstanced == 1)
                        ? vec3(length(aInstM0.xyz), length(aInstM1.xyz), length(aInstM2.xyz))
                        : uPartSize);
                gl_Position = uViewProj * worldPos;
            }
        """

        private const val FRAG = """#version 300 es
            precision highp float;
            precision highp int;

            in vec3 vWorldPos;
            in vec3 vWorldNormal;
            in vec3 vLocalPos;
            in vec3 vLocalNormal;
            in vec2 vUv;
            in float vFaceFlag;
            in vec4 vShadowCoord;
            in vec3 vVertColor;
            flat in vec4 vInstColorAlpha;
            flat in vec4 vInstMatParams;
            flat in vec3 vInstPartSize;

            uniform int uInstanced;
            uniform int uStaticBatch;
            uniform int uUseVertexColor;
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
            uniform vec4 uTexScaleOffset;
            uniform int uDecalFace;
            uniform int uHasNormalMap;
            uniform sampler2D uNormalTex;
            uniform int uHasRoughnessMap;
            uniform sampler2D uRoughnessTex;
            uniform int uHasMetalnessMap;
            uniform sampler2D uMetalnessTex;
            uniform sampler2D uSpotShadowMap;
            uniform int uLightShadowCount;
            uniform mat4 uLightShadowMatrices[4];
            uniform sampler2D uSceneColorTex;
            uniform int uHasSceneColor;
            uniform vec2 uViewportSize;
            uniform int uHasLightGrid;
            uniform sampler2D uLightTileTex;
            uniform int uLightCount;
            uniform vec4 uLightPosRange[32];
            uniform vec4 uLightColorBright[32];
            uniform vec4 uLightDirCone[32];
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
            uniform int uHasEnvCube;
            uniform samplerCube uEnvCube;
            uniform float uEnvSpecularScale;
            uniform int uShapeType; // 0=Box, 1=Ball, 2=Cylinder
            uniform int uOutlinePass;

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

            float computeDynamicShadow(int idx, vec3 N, vec3 lDir) {
                if (idx >= uLightShadowCount || uShadowEnabled == 0) return 1.0;
                vec4 sc = uLightShadowMatrices[idx] * vec4(vWorldPos, 1.0);
                if (sc.w <= 0.01) return 1.0;
                vec3 proj = sc.xyz / sc.w;
                proj = proj * 0.5 + 0.5;
                if (proj.x < 0.01 || proj.x > 0.99 || proj.y < 0.01 || proj.y > 0.99 || proj.z > 1.0) {
                    return 1.0;
                }
                float qx = float(idx % 2) * 0.5;
                float qy = float(idx / 2) * 0.5;
                vec2 atlasUv = vec2(qx + proj.x * 0.5, qy + proj.y * 0.5);
                float bias = max(0.0035 * (1.0 - max(dot(N, lDir), 0.0)), 0.0012);
                vec2 texel = vec2(1.0 / 512.0);
                float shadow = 0.0;
                shadow += (proj.z - bias > texture(uSpotShadowMap, atlasUv + vec2(-0.5, -0.5) * texel).r) ? 0.0 : 1.0;
                shadow += (proj.z - bias > texture(uSpotShadowMap, atlasUv + vec2(0.5, -0.5) * texel).r) ? 0.0 : 1.0;
                shadow += (proj.z - bias > texture(uSpotShadowMap, atlasUv + vec2(-0.5, 0.5) * texel).r) ? 0.0 : 1.0;
                shadow += (proj.z - bias > texture(uSpotShadowMap, atlasUv + vec2(0.5, 0.5) * texel).r) ? 0.0 : 1.0;
                return shadow * 0.25;
            }

            bool decalFaceMatches(vec3 ln, int faceToken) {
                if (faceToken < 0) return true;
                if (faceToken == 0) return ln.x > 0.55;
                if (faceToken == 1) return ln.y > 0.55;
                if (faceToken == 2) return ln.z > 0.55;
                if (faceToken == 3) return ln.x < -0.55;
                if (faceToken == 4) return ln.y < -0.55;
                if (faceToken == 5) return ln.z < -0.55;
                return true;
            }

            vec2 resolveSurfaceUv(vec3 studPos, vec3 partSize, vec3 ln) {
                vec2 rawUv = vUv;
                if (uShapeType == 1) { // Ball: spherical equirectangular projection
                    vec3 d = normalize(vLocalPos + ln * 0.001);
                    float u = atan(d.z, d.x) / 6.2831853 + 0.5;
                    float v = acos(clamp(d.y, -1.0, 1.0)) / 3.1415926;
                    rawUv = vec2(u, v);
                    if (uTexScaleOffset.x > 0.001 && uTexScaleOffset.y > 0.001) {
                        return (rawUv * vec2(partSize.x * 3.1416, partSize.y * 1.5708) + uTexScaleOffset.zw) / uTexScaleOffset.xy;
                    }
                    return rawUv;
                } else if (uShapeType == 2 && abs(ln.x) < 0.7) { // Cylinder barrel: cylindrical projection along X
                    float u = atan(ln.z, ln.y) / 6.2831853 + 0.5;
                    float v = clamp(vLocalPos.x + 0.5, 0.0, 1.0);
                    rawUv = vec2(u, v);
                    if (uTexScaleOffset.x > 0.001 && uTexScaleOffset.y > 0.001) {
                        return (vec2(u * 3.1416 * partSize.y, studPos.x + partSize.x * 0.5) + uTexScaleOffset.zw) / uTexScaleOffset.xy;
                    }
                    return rawUv;
                }
                if (uTexScaleOffset.x > 0.001 && uTexScaleOffset.y > 0.001) {
                    vec2 planeUv;
                    if (abs(ln.y) > 0.55) {
                        planeUv = studPos.xz + partSize.xz * 0.5;
                    } else if (abs(ln.z) > 0.55) {
                        planeUv = vec2(studPos.x, -studPos.y) + vec2(partSize.x, partSize.y) * 0.5;
                    } else {
                        planeUv = vec2(studPos.z, -studPos.y) + vec2(partSize.z, partSize.y) * 0.5;
                    }
                    return (planeUv + uTexScaleOffset.zw) / uTexScaleOffset.xy;
                }
                return rawUv;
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

            float distributionGGX(vec3 N, vec3 H, float roughness) {
                float a = roughness * roughness;
                float a2 = a * a;
                float nDotH = max(dot(N, H), 0.0);
                float denom = (nDotH * nDotH * (a2 - 1.0) + 1.0);
                return a2 / max(3.1415926 * denom * denom, 0.0001);
            }

            float geometrySchlickGGX(float nDotV, float roughness) {
                float r = roughness + 1.0;
                float k = (r * r) / 8.0;
                return nDotV / max(nDotV * (1.0 - k) + k, 0.0001);
            }

            void main() {
                if (uOutlinePass == 1) {
                    fragColor = vec4(uHighlightOutlineColor, clamp(uHighlightOutlineAlpha, 0.05, 1.0));
                    return;
                }
                vec3 N = normalize(vWorldNormal);
                vec3 origN = N;
                vec3 V = normalize(uCameraPos - vWorldPos);
                vec3 L = normalize(uSunDir);

                bool usePerItemAttribs = (uInstanced == 1 || uStaticBatch == 1);
                vec3 effBaseColor = usePerItemAttribs ? vInstColorAlpha.rgb : uBaseColor;
                float effAlpha = usePerItemAttribs ? vInstColorAlpha.a : uAlpha;
                int effMaterialId = usePerItemAttribs ? int(vInstMatParams.x + 0.5) : uMaterialId;
                int effTopSurface = usePerItemAttribs ? int(vInstMatParams.y + 0.5) : uTopSurface;
                int effBottomSurface = usePerItemAttribs ? int(vInstMatParams.z + 0.5) : uBottomSurface;
                float effReflectance = usePerItemAttribs ? vInstMatParams.w : uReflectance;
                vec3 effPartSize = vInstPartSize;

                vec3 albedo = (uUseVertexColor == 1) ? vVertColor : effBaseColor;
                vec3 studPos = (uUseVertexColor == 1 || uStaticBatch == 1) ? vWorldPos : (vLocalPos * effPartSize);
                vec2 surfUv = vUv;

                if (uHasTexture == 1 && decalFaceMatches(vLocalNormal, uDecalFace)) {
                    surfUv = resolveSurfaceUv(studPos, effPartSize, vLocalNormal);
                    vec4 texel = texture(uAlbedoTex, surfUv);
                    albedo = mix(albedo, texel.rgb, texel.a);
                }
                if (uHasNormalMap == 1) {
                    vec3 mapN = texture(uNormalTex, surfUv).xyz * 2.0 - 1.0;
                    mat3 tbn = cotangentFrame(N, -V, surfUv);
                    N = normalize(tbn * mapN);
                }
                float specStrength = 0.25;
                float shininess = 32.0;
                float pbrMetallic = 0.0;
                float alpha = effAlpha;
                float fresnel = pow(1.0 - max(dot(N, V), 0.0), 3.0);

                vec2 triUv = (abs(N.y) > 0.6) ? studPos.xz : ((abs(N.x) > 0.6) ? studPos.zy : studPos.xy);

                // Procedural 1:1 Roblox Material appearance
                if (effMaterialId == 1) { // SmoothPlastic
                    specStrength = 0.35;
                    shininess = 48.0;
                } else if (effMaterialId == 2 || effMaterialId == 3) { // Wood / WoodPlanks
                    float grain = fbm(vec2(triUv.x * 1.4, triUv.y * 6.0));
                    albedo *= (0.82 + 0.28 * grain);
                    if (effMaterialId == 3) {
                        float seam = smoothstep(0.03, 0.07, abs(fract(triUv.y * 0.75) - 0.5));
                        albedo *= mix(0.65, 1.0, seam);
                    }
                    specStrength = 0.12;
                } else if (effMaterialId == 4 || effMaterialId == 7) { // Marble / Granite
                    float vein = abs(sin(triUv.x * 1.1 + fbm(triUv * 1.5) * 4.5));
                    albedo = mix(albedo * 0.72, albedo * 1.12, smoothstep(0.1, 0.85, vein));
                    specStrength = 0.45;
                    shininess = 64.0;
                } else if (effMaterialId == 5 || effMaterialId == 6 || effMaterialId == 9 || effMaterialId == 10) { // Slate / Concrete / Cobblestone
                    float grit = fbm(triUv * 2.5);
                    albedo *= (0.80 + 0.30 * grit);
                    if (effMaterialId == 10) {
                        vec2 cell = fract(triUv * 0.8);
                        float border = smoothstep(0.05, 0.1, min(min(cell.x, 1.0 - cell.x), min(cell.y, 1.0 - cell.y)));
                        albedo *= mix(0.62, 1.0, border);
                    }
                    specStrength = 0.08;
                } else if (effMaterialId == 8) { // Brick
                    vec2 bUv = triUv * vec2(0.5, 1.0);
                    float row = floor(bUv.y);
                    bUv.x += mod(row, 2.0) * 0.5;
                    vec2 f = fract(bUv);
                    float mortar = smoothstep(0.04, 0.08, min(min(f.x, 1.0 - f.x), min(f.y, 1.0 - f.y)));
                    albedo = mix(albedo * 0.45 + vec3(0.18), albedo * (0.9 + 0.2 * hash2(floor(bUv))), mortar);
                    specStrength = 0.10;
                } else if (effMaterialId == 11 || effMaterialId == 12 || effMaterialId == 13 || effMaterialId == 14) { // Metal / DiamondPlate / Foil
                    specStrength = 0.85;
                    shininess = 96.0;
                    if (effMaterialId == 12) {
                        vec2 d = abs(fract(triUv * 1.5) - 0.5);
                        float bump = smoothstep(0.28, 0.12, max(d.x, d.y));
                        albedo *= (0.88 + 0.24 * bump);
                    } else if (effMaterialId == 11) {
                        float rust = fbm(triUv * 1.8);
                        albedo = mix(albedo, vec3(0.45, 0.24, 0.12), smoothstep(0.55, 0.85, rust) * 0.55);
                        specStrength = 0.45;
                    }
                } else if (effMaterialId == 15) { // Grass
                    float g = fbm(triUv * 3.5);
                    albedo *= (0.78 + 0.34 * g);
                    specStrength = 0.05;
                } else if (effMaterialId == 16) { // Sand
                    float s = fbm(triUv * 4.5);
                    albedo *= (0.88 + 0.22 * s);
                    specStrength = 0.12;
                } else if (effMaterialId == 17) { // Fabric
                    float weave = sin(triUv.x * 18.0) * sin(triUv.y * 18.0);
                    albedo *= (0.90 + 0.10 * weave);
                    specStrength = 0.04;
                } else if (effMaterialId == 18 || effMaterialId == 19) { // Ice / Glass
                    specStrength = 1.0;
                    shininess = 128.0;
                    albedo = mix(albedo, vec3(0.85, 0.94, 1.0), fresnel * 0.5);
                    if (effMaterialId == 19) {
                        alpha = clamp(max(alpha, 0.22) + fresnel * 0.35, 0.0, 1.0);
                    }
                } else if (effMaterialId == 20) { // ForceField
                    float ffFresnel = pow(1.0 - max(dot(N, V), 0.0), 2.0);
                    float grid = abs(sin(triUv.x * 3.2 + uTime * 2.0) * sin(triUv.y * 3.2 - uTime * 1.6));
                    float pulse = 0.45 + 0.55 * ffFresnel + 0.35 * smoothstep(0.65, 0.98, grid);
                    vec3 ffColor = albedo * (1.2 + pulse);
                    fragColor = vec4(ffColor, clamp(0.28 + ffFresnel * 0.55, 0.15, 0.9));
                    return;
                } else if (effMaterialId == 21) { // Neon (self-illuminated glow)
                    float core = 0.95 + 0.25 * max(dot(N, V), 0.0);
                    vec3 neonCol = albedo * core * 1.35;
                    float dist = length(uCameraPos - vWorldPos);
                    float fogF = clamp((dist - uFogStart) / max(uFogEnd - uFogStart, 1.0), 0.0, 1.0);
                    fragColor = vec4(mix(neonCol, uFogColor, fogF * 0.5), alpha);
                    return;
                } else if (effMaterialId == 22) { // Water
                    float wave1 = sin(vWorldPos.x * 1.3 + uTime * 2.2) * cos(vWorldPos.z * 1.1 - uTime * 1.7);
                    float wave2 = sin((vWorldPos.x + vWorldPos.z) * 2.4 - uTime * 3.1);
                    N = normalize(N + vec3(wave1 * 0.14, 0.0, wave2 * 0.14));
                    fresnel = pow(1.0 - max(dot(N, V), 0.0), 3.0);
                    specStrength = 1.15;
                    shininess = 116.0;
                    albedo = mix(albedo, vec3(0.18, 0.55, 0.85), 0.35 + 0.15 * wave1);
                }

                // Classic 1:1 Roblox Studs & Inlets on Top/Bottom faces
                if (uStudsEnabled == 1 && effMaterialId == 0 && uUseVertexColor == 0) {
                    int fFlag = int(vFaceFlag + 0.5);
                    if ((fFlag == 1 && (effTopSurface == 3 || effTopSurface == 5)) ||
                        (fFlag == 2 && (effBottomSurface == 4 || effBottomSurface == 5))) {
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

                // PBR SurfaceAppearance Roughness & Metalness modulation + Cook-Torrance GGX Fresnel
                float roughness = clamp(1.0 - (shininess / 140.0), 0.08, 0.92);
                if (effMaterialId >= 11 && effMaterialId <= 14) pbrMetallic = max(pbrMetallic, 0.72);
                if (uHasRoughnessMap == 1) {
                    roughness = clamp(texture(uRoughnessTex, surfUv).g, 0.04, 1.0);
                    shininess = mix(140.0, 8.0, roughness);
                    specStrength = mix(0.95, 0.12, roughness);
                }
                if (uHasMetalnessMap == 1) {
                    pbrMetallic = clamp(texture(uMetalnessTex, surfUv).b, 0.0, 1.0);
                    specStrength = mix(specStrength, 1.25, pbrMetallic);
                }

                // Hemisphere ambient + Directional Sun + Cook-Torrance GGX Specular + PCF Shadows
                float hemi = N.y * 0.5 + 0.5;
                vec3 ambient = mix(uAmbientColor, uOutdoorAmbient, hemi) * 0.78;
                float nDotL = max(dot(N, L), 0.0);
                float nDotV = max(dot(N, V), 0.001);
                float shadow = computeShadow(N, L);
                vec3 sunDiffuse = uSunColor * nDotL * shadow * (1.0 - pbrMetallic * 0.65);

                vec3 H = normalize(L + V);
                vec3 F0 = mix(vec3(0.04), albedo, pbrMetallic);
                vec3 F = F0 + (1.0 - F0) * pow(1.0 - max(dot(H, V), 0.0), 5.0);
                float ndf = distributionGGX(N, H, roughness);
                float geo = geometrySchlickGGX(nDotV, roughness) * geometrySchlickGGX(max(nDotL, 0.001), roughness);
                vec3 ggxSpec = (ndf * geo * F) / max(4.0 * nDotV * max(nDotL, 0.001), 0.001);
                float blinn = pow(max(dot(N, H), 0.0), shininess) * specStrength;
                vec3 specTerm = mix(F * blinn, ggxSpec, 0.55) * uSunColor * shadow * step(0.01, nDotL);

                // Dynamic Point / Spot / Surface Lights (tiled up to 32 active scene lights) with dynamic shadow atlas sampling
                vec3 dynLight = vec3(0.0);
                if (uLightCount > 0) {
                    if (uHasLightGrid == 1) {
                        ivec2 tileCoord = clamp(
                            ivec2(floor((gl_FragCoord.xy / max(uViewportSize, vec2(1.0))) * vec2(16.0, 8.0))),
                            ivec2(0),
                            ivec2(15, 7)
                        );
                        vec4 t0 = texelFetch(uLightTileTex, ivec2(tileCoord.x * 2, tileCoord.y), 0);
                        vec4 t1 = texelFetch(uLightTileTex, ivec2(tileCoord.x * 2 + 1, tileCoord.y), 0);
                        for (int k = 0; k < 8; k++) {
                            float enc;
                            if (k == 0) enc = t0.r;
                            else if (k == 1) enc = t0.g;
                            else if (k == 2) enc = t0.b;
                            else if (k == 3) enc = t0.a;
                            else if (k == 4) enc = t1.r;
                            else if (k == 5) enc = t1.g;
                            else if (k == 6) enc = t1.b;
                            else enc = t1.a;
                            int rawIdx = int(enc * 255.0 + 0.5);
                            if (rawIdx <= 0) break;
                            int idx = rawIdx - 1;
                            if (idx >= uLightCount) continue;
                            vec4 pr = uLightPosRange[idx];
                            vec4 cb = uLightColorBright[idx];
                            vec4 dc = uLightDirCone[idx];
                            vec3 toLight = pr.xyz - vWorldPos;
                            float d = length(toLight);
                            if (d < pr.w) {
                                vec3 lDir = toLight / max(d, 0.001);
                                float atten = pow(1.0 - (d / pr.w), 1.6) * cb.w;
                                if (dc.w > -0.95) {
                                    float spotDot = dot(-lDir, normalize(dc.xyz));
                                    atten *= smoothstep(dc.w, min(dc.w + 0.14, 0.999), spotDot);
                                }
                                float dynShadow = (idx < 4) ? computeDynamicShadow(idx, N, lDir) : 1.0;
                                float lDiff = max(dot(N, lDir), 0.0);
                                dynLight += cb.rgb * (lDiff * 0.85 + 0.15) * atten * dynShadow;
                            }
                        }
                    } else {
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
                                float dynShadow = (i < 4) ? computeDynamicShadow(i, N, lDir) : 1.0;
                                float lDiff = max(dot(N, lDir), 0.0);
                                dynLight += cb.rgb * (lDiff * 0.85 + 0.15) * atten * dynShadow;
                            }
                        }
                    }
                }

                vec3 lit = albedo * (ambient + sunDiffuse + dynLight) + specTerm;

                // Screen-Space Refraction for Glass (19) & Water (22)
                if (uHasSceneColor == 1 && (effMaterialId == 19 || effMaterialId == 22)) {
                    vec2 screenUv = gl_FragCoord.xy / max(uViewportSize, vec2(1.0));
                    vec2 refractShift = (effMaterialId == 22)
                        ? (N.xz - origN.xz) * 0.16
                        : cross(N, V).xy * 0.028;
                    vec3 sceneBehind = texture(uSceneColorTex, clamp(screenUv + refractShift, vec2(0.002), vec2(0.998))).rgb;
                    vec3 glassTint = mix(vec3(1.0), albedo, (effMaterialId == 22) ? 0.42 : 0.25);
                    float surfCoverage = clamp(alpha * 0.48 + fresnel * 0.46, 0.15, 0.92);
                    lit = mix(sceneBehind * glassTint, lit, surfCoverage);
                    alpha = 1.0;
                }

                // Sky Cubemap IBL Specular + Fresnel Reflectance
                float iblWeight = clamp(effReflectance * 0.72 + pbrMetallic * (1.0 - roughness * 0.75) * 0.55 + (1.0 - roughness) * 0.12 * fresnel, 0.0, 0.9) * uEnvSpecularScale;
                if (iblWeight > 0.01) {
                    vec3 R = reflect(-V, N);
                    vec3 envSample = (uHasEnvCube == 1)
                        ? texture(uEnvCube, R).rgb
                        : mix(vec3(0.55, 0.72, 0.92), vec3(0.22, 0.45, 0.82), clamp(R.y, 0.0, 1.0));
                    vec3 reflTint = mix(envSample, envSample * albedo, pbrMetallic);
                    lit = mix(lit, reflTint, iblWeight);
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
