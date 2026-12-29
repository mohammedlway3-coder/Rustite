package dev.rustite

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.util.Base64
import com.caverock.androidsvg.SVG
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.json.JSONArray

/**
 * Decodes page-local image pixels and sanitized inline SVG. Raster images still
 * obey the page's same-origin/CORS canvas rules; this code does not bypass them.
 */
internal object RustiteQrPageDetector {
    fun decodeDataUri(dataUri: String): String? {
        if (!dataUri.startsWith("data:image/", ignoreCase = true) ||
            dataUri.length > 1_500_000 || !dataUri.contains(";base64,")
        ) return null
        val mime = dataUri.substringAfter("data:").substringBefore(';').lowercase()
        val encoded = dataUri.substringAfter(";base64,", "")
        val bytes = try { Base64.decode(encoded, Base64.DEFAULT) } catch (_: Exception) { return null }
        if (bytes.isEmpty() || bytes.size > 1024 * 1024) return null
        val bitmap = if (mime == "image/svg+xml") {
            rasterizeInlineSvg(bytes) ?: return null
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) return null
            val sample = maxOf(1, Integer.highestOneBit(maxOf(bounds.outWidth, bounds.outHeight) / 1024))
            BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: return null
        }
        return decodeBitmap(bitmap)
    }

    private fun rasterizeInlineSvg(bytes: ByteArray): Bitmap? {
        if (bytes.size > 512 * 1024) return null
        val source = try { String(bytes, Charsets.UTF_8) } catch (_: Exception) { return null }
        val lower = source.lowercase()
        // SVG is untrusted page input. Accept vector paths/shapes only, not active
        // content, embedded documents, external images, or external references.
        if (!lower.contains("<svg") ||
            lower.contains("<script") ||
            lower.contains("<foreignobject") ||
            lower.contains("<image") ||
            lower.contains("<!doctype") ||
            lower.contains("<!entity") ||
            lower.contains("@import") ||
            lower.contains("http:") || lower.contains("https:") || lower.contains("javascript:") ||
            Regex("""(?i)url\(\s*["']?(?!#)""").containsMatchIn(source) ||
            Regex("""(?i)(?:href|xlink:href)\s*=\s*["']\s*(?!#)[^"']+["']""").containsMatchIn(source)
        ) return null
        return try {
            val svg = SVG.getFromString(source)
            val bitmap = Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            svg.renderToCanvas(canvas, RectF(0f, 0f, 1024f, 1024f))
            bitmap
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeBitmap(bitmap: Bitmap): String? {
        return try {
            val width = bitmap.width
            val height = bitmap.height
            if (width !in 1..2048 || height !in 1..2048) return null
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val source = RGBLuminanceSource(width, height, pixels)
            val hints = mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.ALSO_INVERTED to true,
                DecodeHintType.CHARACTER_SET to "UTF-8"
            )
            val reader = MultiFormatReader().apply { setHints(hints) }
            try {
                reader.decode(BinaryBitmap(HybridBinarizer(source))).text
            } catch (_: Exception) {
                reader.reset()
                reader.decode(BinaryBitmap(GlobalHistogramBinarizer(source))).text
            }
        } catch (_: Exception) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    fun decodeResults(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val unwrapped = try { JSONArray(raw) } catch (_: Exception) {
                val text = org.json.JSONTokener(raw).nextValue() as? String ?: return emptyList()
                JSONArray(text)
            }
            (0 until minOf(unwrapped.length(), 16)).mapNotNull { index ->
                decodeDataUri(unwrapped.optString(index))
            }.distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Scan loaded images, canvases and inline SVG throughout the document, not
     * only the first screen. Scroll/retry triggers pick up lazy-loaded images.
     */
    const val SCAN_PAGE_SCRIPT = """
      (function(){
        const out=[];
        const seen=new Set();
        const nodes=document.querySelectorAll('img,canvas,svg');
        let checked=0;
        for(const node of nodes){
          if(checked++>=180||out.length>=16) break;
          try{
            const rect=node.getBoundingClientRect();
            const style=getComputedStyle(node);
            if(rect.width<44||rect.height<44||style.display==='none'||
               style.visibility==='hidden'||Number(style.opacity)===0) continue;
            const ratio=rect.width/rect.height;
            if(ratio<0.60||ratio>1.65) continue;
            let data='';
            if(node instanceof SVGElement && node.tagName.toLowerCase()==='svg'){
              const svgText=new XMLSerializer().serializeToString(node);
              if(svgText.length>512000||/<script|<foreignObject|<image|<!DOCTYPE|<!ENTITY/i.test(svgText)) continue;
              const bytes=new TextEncoder().encode(svgText);
              let binary='';
              for(let i=0;i<bytes.length;i+=0x8000)
                binary+=String.fromCharCode.apply(null,bytes.subarray(i,Math.min(i+0x8000,bytes.length)));
              data='data:image/svg+xml;base64,'+btoa(binary);
            }else{
              const w=node instanceof HTMLImageElement?node.naturalWidth:node.width;
              const h=node instanceof HTMLImageElement?node.naturalHeight:node.height;
              if(!w||!h||w>4096||h>4096) continue;
              if(node instanceof HTMLImageElement&&!node.complete) continue;
              const scale=Math.min(1,768/Math.max(w,h));
              const canvas=document.createElement('canvas');
              canvas.width=Math.max(1,Math.round(w*scale));
              canvas.height=Math.max(1,Math.round(h*scale));
              const ctx=canvas.getContext('2d',{willReadFrequently:true});
              ctx.fillStyle='#fff';ctx.fillRect(0,0,canvas.width,canvas.height);
              ctx.drawImage(node,0,0,canvas.width,canvas.height);
              data=canvas.toDataURL('image/png');
            }
            if(data.length<100||data.length>700000||seen.has(data)) continue;
            seen.add(data);out.push(data);
          }catch(_){}
        }
        return JSON.stringify(out);
      })()
    """

    fun tripleTapScript(x: Float, y: Float): String {
        val px = x.coerceAtLeast(0f)
        val py = y.coerceAtLeast(0f)
        return """
          (function(){
            try{
              const node=document.elementFromPoint($px,$py);
              const target=node&&node.closest?node.closest('img,canvas,svg'):null;
              if(!target) return '';
              if(target instanceof SVGElement && target.tagName.toLowerCase()==='svg'){
                const svgText=new XMLSerializer().serializeToString(target);
                if(svgText.length>512000||/<script|<foreignObject|<image|<!DOCTYPE|<!ENTITY/i.test(svgText)) return '';
                const bytes=new TextEncoder().encode(svgText);
                let binary='';
                for(let i=0;i<bytes.length;i+=0x8000)
                  binary+=String.fromCharCode.apply(null,bytes.subarray(i,Math.min(i+0x8000,bytes.length)));
                return 'data:image/svg+xml;base64,'+btoa(binary);
              }
              const w=target instanceof HTMLImageElement?target.naturalWidth:target.width;
              const h=target instanceof HTMLImageElement?target.naturalHeight:target.height;
              if(!w||!h||w>4096||h>4096) return '';
              if(target instanceof HTMLImageElement&&!target.complete) return '';
              const scale=Math.min(1,768/Math.max(w,h));
              const c=document.createElement('canvas');
              c.width=Math.max(1,Math.round(w*scale));c.height=Math.max(1,Math.round(h*scale));
              const ctx=c.getContext('2d');ctx.fillStyle='#fff';ctx.fillRect(0,0,c.width,c.height);
              ctx.drawImage(target,0,0,c.width,c.height);
              const data=c.toDataURL('image/png');
              return data.length<=1500000?data:'';
            }catch(_){return '';}
          })()
        """.trimIndent()
    }
}
