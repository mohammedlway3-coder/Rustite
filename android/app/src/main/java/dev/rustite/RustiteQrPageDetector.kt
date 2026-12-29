package dev.rustite

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.json.JSONArray

/**
 * Reads QR pixels extracted by a page-local canvas. Canvas extraction is subject
 * to browser same-origin/CORS rules; unreadable cross-origin images are skipped.
 */
internal object RustiteQrPageDetector {
    fun decodeDataUri(dataUri: String): String? {
        if (!dataUri.startsWith("data:image/", ignoreCase = true) ||
            dataUri.length > 1_500_000 || !dataUri.contains(";base64,")
        ) return null
        val encoded = dataUri.substringAfter(";base64,", "")
        val bytes = try { Base64.decode(encoded, Base64.DEFAULT) } catch (_: Exception) { return null }
        if (bytes.isEmpty() || bytes.size > 1024 * 1024) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) return null
        val sample = maxOf(1, Integer.highestOneBit(maxOf(bounds.outWidth, bounds.outHeight) / 1024))
        val bitmap = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null
        return try {
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val source = RGBLuminanceSource(width, height, pixels)
            val hints = mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.CHARACTER_SET to "UTF-8"
            )
            MultiFormatReader().apply { setHints(hints) }
                .decode(BinaryBitmap(HybridBinarizer(source))).text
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
            (0 until minOf(unwrapped.length(), 8)).mapNotNull { index ->
                decodeDataUri(unwrapped.optString(index))
            }.distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Scan visible image/canvas elements without reading page text or submitting data. */
    const val SCAN_PAGE_SCRIPT = """
      (function(){
        const out=[];
        const seen=new Set();
        const nodes=[...document.images,...document.querySelectorAll('canvas')].slice(0,24);
        for(const node of nodes){
          try{
            const w=node instanceof HTMLImageElement?node.naturalWidth:node.width;
            const h=node instanceof HTMLImageElement?node.naturalHeight:node.height;
            if(!w||!h||w<72||h<72||w>4096||h>4096) continue;
            const ratio=w/h;if(ratio<0.65||ratio>1.5) continue;
            const rect=node.getBoundingClientRect();
            if(rect.bottom<0||rect.right<0||rect.top>innerHeight||rect.left>innerWidth) continue;
            const scale=Math.min(1,512/Math.max(w,h));
            const canvas=document.createElement('canvas');
            canvas.width=Math.max(1,Math.round(w*scale));
            canvas.height=Math.max(1,Math.round(h*scale));
            const ctx=canvas.getContext('2d',{willReadFrequently:true});
            ctx.drawImage(node,0,0,canvas.width,canvas.height);
            const data=canvas.toDataURL('image/png');
            if(data.length<100||data.length>200000||seen.has(data)) continue;
            seen.add(data);out.push(data);
            if(out.length>=6) break;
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
              const target=node&&node.closest?node.closest('img,canvas'):null;
              if(!target) return '';
              const w=target instanceof HTMLImageElement?target.naturalWidth:target.width;
              const h=target instanceof HTMLImageElement?target.naturalHeight:target.height;
              if(!w||!h||w>4096||h>4096) return '';
              const scale=Math.min(1,768/Math.max(w,h));
              const c=document.createElement('canvas');
              c.width=Math.max(1,Math.round(w*scale));c.height=Math.max(1,Math.round(h*scale));
              c.getContext('2d').drawImage(target,0,0,c.width,c.height);
              const data=c.toDataURL('image/png');
              return data.length<=1500000?data:'';
            }catch(_){return '';}
          })()
        """.trimIndent()
    }
}
