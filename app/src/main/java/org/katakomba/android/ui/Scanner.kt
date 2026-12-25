package org.katakomba.android.ui

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.PlanarYUVLuminanceSource
import org.katakomba.android.Etat
import org.katakomba.android.Qr
import org.katakomba.android.R
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Caméra plein écran.  Les images ne quittent pas la mémoire du téléphone. */
@Composable
fun Scanner(lu: (String) -> Unit, fichier: () -> Unit, fermer: () -> Unit) {
    val c = LocalContext.current
    var permis by remember {
        mutableStateOf(c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var refuse by remember { mutableStateOf(false) }
    val demande = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permis = it
        refuse = !it
    }
    LaunchedEffect(Unit) { if (!permis) demande.launch(Manifest.permission.CAMERA) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var lampe by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (permis) {
            Camera(lu) { camera = it }
            Viseur()
        }
        if (refuse) Box(Modifier.fillMaxSize().padding(40.dp), contentAlignment = Alignment.Center) {
            Tuile(R.drawable.s_image, R.string.qr_image, Cyan, appui = fichier)
        }
        Row(
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 36.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            Rond(R.drawable.s_close, R.string.fermer, false, fermer)
            if (camera?.cameraInfo?.hasFlashUnit() == true) {
                Rond(R.drawable.s_flashlight_on, R.string.lampe, lampe) {
                    lampe = !lampe
                    camera?.cameraControl?.enableTorch(lampe)
                }
            }
            Rond(R.drawable.s_folder_open, R.string.fichier, false, fichier)
        }
    }
}

@Composable
private fun Rond(icone: Int, texte: Int, actif: Boolean, appui: () -> Unit) = IconButton(
    appui, Modifier.size(64.dp).clip(CircleShape).background(if (actif) Violet else Color(0xB0201A35)),
) { Icone(icone, if (actif) Fond else Clair, 28.dp, stringResource(texte)) }

@Composable
private fun Camera(lu: (String) -> Unit, prete: (Camera) -> Unit) {
    val c = LocalContext.current
    val cycle = LocalLifecycleOwner.current
    val recevoir by rememberUpdatedState(lu)
    val vue = remember { PreviewView(c) }
    DisposableEffect(cycle) {
        val fil = Executors.newSingleThreadExecutor()
        val fini = AtomicBoolean(false)
        var source: ProcessCameraProvider? = null
        val attente = ProcessCameraProvider.getInstance(c)
        attente.addListener({
            if (fini.get()) return@addListener
            try {
                val p = attente.get().also { source = it }
                val apercu = Preview.Builder().build().apply { surfaceProvider = vue.surfaceProvider }
                val analyse = ImageAnalysis.Builder().setResolutionSelector(
                    // Un .conf donne un code dense : 720p au moins.
                    ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    ).build()
                ).build()
                analyse.setAnalyzer(fil) { image ->
                    val texte = image.use(::decoder)
                    if (texte != null && fini.compareAndSet(false, true)) vue.post { recevoir(texte) }
                }
                val dos = if (p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA
                else CameraSelector.DEFAULT_FRONT_CAMERA
                prete(p.bindToLifecycle(cycle, dos, apercu, analyse))
            } catch (e: Exception) {
                Etat.noter("Caméra indisponible : ${e.javaClass.simpleName}")
            }
        }, ContextCompat.getMainExecutor(c))
        onDispose {
            fini.set(true)
            source?.unbindAll()
            fil.shutdown()
        }
    }
    AndroidView({ vue }, Modifier.fillMaxSize())
}

/** Le plan de luminance suffit ; un QR code se lit dans tous les sens. */
private fun decoder(image: ImageProxy): String? {
    val plan = image.planes[0]
    val octets = ByteArray(plan.buffer.remaining()).also(plan.buffer::get)
    // La dernière ligne du tampon peut être plus courte que les autres.
    val hauteur = minOf(image.height, octets.size / plan.rowStride)
    return Qr.lire(
        PlanarYUVLuminanceSource(octets, plan.rowStride, hauteur, 0, 0, image.width, hauteur, false)
    )
}

/** Cadre clair au milieu d'un voile sombre. */
@Composable
private fun Viseur() = Canvas(Modifier.fillMaxSize()) {
    val cote = size.width * .72f
    val r = Rect(Offset((size.width - cote) / 2, (size.height - cote) / 2.4f), androidx.compose.ui.geometry.Size(cote, cote))
    val rayon = 28.dp.toPx()
    val trou = Path().apply { addRoundRect(RoundRect(r, CornerRadius(rayon))) }
    clipPath(trou, ClipOp.Difference) { drawRect(Color(0xA0000000)) }
    val bras = cote * .16f
    val trait = Stroke(5.dp.toPx(), cap = StrokeCap.Round)
    for ((x, y) in listOf(1 to 1, -1 to 1, 1 to -1, -1 to -1)) {
        val cx = if (x > 0) r.left else r.right
        val cy = if (y > 0) r.top else r.bottom
        drawPath(Path().apply {
            moveTo(cx, cy + y * (rayon + bras))
            lineTo(cx, cy + y * rayon)
            quadraticTo(cx, cy, cx + x * rayon, cy)
            lineTo(cx + x * (rayon + bras), cy)
        }, Cyan, style = trait)
    }
}
