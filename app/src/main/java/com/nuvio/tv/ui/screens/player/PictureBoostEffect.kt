package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/** The steps of the picture boost switcher; 0 is off. */
internal val PICTURE_BOOST_LEVELS = listOf(0, 5, 10, 15, 20)

/**
 * Raises contrast, saturation, sharpness and brightness together. [level] is read for every frame,
 * so the strength changes while playing without rebuilding the player.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PictureBoostEffect(private val level: () -> Int) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        PictureBoostShaderProgram(useHdr, level)
}

@androidx.annotation.OptIn(UnstableApi::class)
private class PictureBoostShaderProgram(
    useHdr: Boolean,
    private val level: () -> Int
) : BaseGlShaderProgram(/* useHighPrecisionColorComponents= */ useHdr, /* texturePoolCapacity= */ 1) {
    private val program: GlProgram = try {
        GlProgram(VERTEX_SHADER, FRAGMENT_HEADER + (if (useHdr) HDR_GRADE else SDR_GRADE) + FRAGMENT_MAIN).apply {
            setBufferAttribute(
                "aPosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
        }
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        program.setFloatsUniform("uTexel", floatArrayOf(1f / inputWidth, 1f / inputHeight))
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            program.use()
            program.setSamplerTexIdUniform("uTexture", inputTexId, /* texUnitIndex= */ 0)
            program.setFloatUniform("uStrength", level().coerceIn(0, MAX_LEVEL) / MAX_LEVEL.toFloat())
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            program.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    private companion object {
        const val MAX_LEVEL = 20

        const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            varying highp vec2 vTexCoord;
            void main() {
              gl_Position = aPosition;
              vTexCoord = aPosition.xy * 0.5 + 0.5;
            }
        """

        const val FRAGMENT_HEADER = """
            precision highp float;
            uniform highp sampler2D uTexture;
            uniform vec2 uTexel;
            uniform float uStrength;
            varying highp vec2 vTexCoord;
        """

        // Gamma-encoded BT.709: lift the midtones, add an S-curve, then saturate. Black and white stay put.
        const val SDR_GRADE = """
            const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
            vec3 boost(vec3 center, vec3 blur) {
              float detail = dot(center - blur, LUMA) * 1.2 * uStrength;
              vec3 c = clamp(center + clamp(detail, -0.1, 0.1), 0.0, 1.0);
              c = pow(max(c, vec3(0.00001)), vec3(1.0 - 0.2 * uStrength));
              c = mix(c, c * c * (3.0 - 2.0 * c), 0.4 * uStrength);
              float luma = dot(c, LUMA);
              return clamp(mix(vec3(luma), c, 1.0 + 0.4 * uStrength), 0.0, 1.0);
            }
        """

        // Linear BT.2020 light, 1.0 being the format's peak. Highlights keep their level, so they don't clip.
        const val HDR_GRADE = """
            const vec3 LUMA = vec3(0.2627, 0.6780, 0.0593);
            vec3 boost(vec3 center, vec3 blur) {
              float luma = max(dot(center, LUMA), 0.000001);
              float blurLuma = max(dot(blur, LUMA), 0.000001);
              float sharpen = clamp(pow(luma / blurLuma, 0.5 * uStrength), 0.8, 1.25);
              float grade = (1.0 + 0.2 * uStrength) * pow(luma / 0.002, 0.1 * uStrength);
              grade = mix(grade, 1.0, smoothstep(0.02, 0.2, luma));
              vec3 c = center * sharpen * grade;
              return clamp(mix(vec3(dot(c, LUMA)), c, 1.0 + 0.3 * uStrength), 0.0, 1.0);
            }
        """

        const val FRAGMENT_MAIN = """
            void main() {
              vec4 color = texture2D(uTexture, vTexCoord);
              if (uStrength <= 0.0) {
                gl_FragColor = color;
                return;
              }
              vec3 blur = 0.25 * (
                texture2D(uTexture, vTexCoord + vec2(uTexel.x, 0.0)).rgb +
                texture2D(uTexture, vTexCoord - vec2(uTexel.x, 0.0)).rgb +
                texture2D(uTexture, vTexCoord + vec2(0.0, uTexel.y)).rgb +
                texture2D(uTexture, vTexCoord - vec2(0.0, uTexel.y)).rgb);
              gl_FragColor = vec4(boost(color.rgb, blur), color.a);
            }
        """
    }
}
