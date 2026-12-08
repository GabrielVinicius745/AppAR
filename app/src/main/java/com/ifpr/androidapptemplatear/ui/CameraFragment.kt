package com.ifpr.androidapptemplatear.ui

import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.HitResult
import com.google.ar.core.Plane
import com.google.ar.core.TrackingState
import com.ifpr.androidapptemplatear.R
import io.github.sceneview.SceneView
import io.github.sceneview.ar.ARSceneView
import io.github.sceneview.ar.node.AnchorNode
import io.github.sceneview.math.Position
import io.github.sceneview.node.ModelNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

class CameraFragment : Fragment() {

    private enum class Mode {
        CHECKING,
        AR,
        CAMERA,
        STATIC
    }

    companion object {
        private const val AVAILABILITY_TIMEOUT_MS = 4000L
        private const val AR_TIMEOUT_MS = 15000L
        private const val CAMERA_TIMEOUT_MS = 8000L
    }

    private var mode = Mode.CHECKING

    private var container: FrameLayout? = null
    private var placeButton: ExtendedFloatingActionButton? = null
    private var statusText: TextView? = null
    private var overlay: View? = null

    private var sceneView: SceneView? = null
    private var arView: ARSceneView? = null

    private var modelNode: ModelNode? = null
    private var anchorNode: AnchorNode? = null
    private var placementHit: HitResult? = null

    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraPreview: Preview? = null

    private var loadJob: Job? = null
    private var availabilityJob: Job? = null
    private var arWatchdogJob: Job? = null
    private var cameraWatchdogJob: Job? = null

    private var generation = 0
    private var modelGeneration = 0
    private var pendingAr = false

    private var arTracking = false
    private var cameraStreaming = false

    // Nenhuma guitarra é exibida até o jogador explorar a tela.
    private var currentModelFile = "angus_sg.glb"

    private val guitarras = listOf("angus_sg.glb", "ibanez_jem_guitar.glb", "jimR_jazzmaster.glb")
    private var descobertaAtual: String? = null
    private var distanciaGesto = 0f
    private var ultimoX: Float? = null
    private var quizAberto = false
    private lateinit var investigarButton: ExtendedFloatingActionButton
    private lateinit var buscarOutraButton: ExtendedFloatingActionButton
    private lateinit var textoPontos: TextView
    private lateinit var textoVidas: TextView
    private lateinit var textoExploracao: TextView
    private val localizacaoController = LocalizacaoController(this)

    private data class Pergunta(val musico: String, val correta: String, val opcoes: List<String>)
    private val perguntas = mapOf(
        "angus_sg.glb" to Pergunta("Angus Young (AC/DC)", "Thunderstruck",
            listOf("Thunderstruck", "Enter Sandman", "Smells Like Teen Spirit")),
        "ibanez_jem_guitar.glb" to Pergunta("Steve Vai", "For the Love of God",
            listOf("For the Love of God", "Highway to Hell", "Numb")),
        "jimR_jazzmaster.glb" to Pergunta("Jim Root (Slipknot)", "Psychosocial",
            listOf("Psychosocial", "Sweet Child O' Mine", "Nothing Else Matters"))
    )

    private lateinit var sharedViewModel: SharedModelViewModel

    private val permissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (container != null) {
                when {
                    !granted -> startPreview(useCamera = false)
                    pendingAr -> startAr()
                    else -> startPreview(useCamera = true)
                }
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(
            R.layout.fragment_camera,
            parent,
            false
        )
    }

    override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?
    ) {
        super.onViewCreated(view, savedInstanceState)

        container = view.findViewById(R.id.sceneContainer)
        placeButton = view.findViewById(R.id.place)
        investigarButton = view.findViewById(R.id.investigar)
        buscarOutraButton = view.findViewById(R.id.buscarOutra)
        textoPontos = view.findViewById(R.id.textPontuacao)
        textoVidas = view.findViewById(R.id.textVidas)
        textoExploracao = view.findViewById(R.id.textExploracao)

        createControls()
        investigarButton.visibility = View.GONE
        buscarOutraButton.visibility = View.GONE
        investigarButton.setOnClickListener { abrirQuiz() }
        buscarOutraButton.setOnClickListener { iniciarNovaBusca() }

        sharedViewModel = ViewModelProvider(requireActivity())[SharedModelViewModel::class.java]
        sharedViewModel.pontuacao.observe(viewLifecycleOwner) { textoPontos.text = "Pontos: $it" }
        sharedViewModel.vidas.observe(viewLifecycleOwner) { textoVidas.text = "Vidas: $it" }
        sharedViewModel.jogoEncerrado.observe(viewLifecycleOwner) { encerrado ->
            if (encerrado == true) {
                placeButton?.isEnabled = false
                investigarButton.isEnabled = false
                encerrarJogo("Você perdeu todas as vidas.")
            }
        }

        sharedViewModel =
            ViewModelProvider(requireActivity())[
                SharedModelViewModel::class.java
            ]

        // A seleção anterior não deve reaparecer automaticamente ao abrir a câmera.
        // O modelo só será carregado depois de um gesto de exploração.
        sharedViewModel.selectedModel.observe(viewLifecycleOwner) { path ->
            if (descobertaAtual != null && !path.isNullOrBlank() && path != currentModelFile) {
                currentModelFile = path
                loadModel()
            }
        }

        placeButton?.setOnClickListener {
            when (mode) {
                Mode.AR -> placeModel()

                Mode.CAMERA,
                Mode.STATIC -> {
                    startPreview(useCamera = mode == Mode.CAMERA)
                }

                Mode.CHECKING -> Unit
            }
        }

        localizacaoController.conectar(view as ViewGroup) { arquivo ->
            if (sharedViewModel.jogoEncerrado.value != true) {
                sharedViewModel.registrarEncontro(arquivo)
                val guitarra = if (arquivo in guitarras) arquivo else
                    guitarras.firstOrNull { !sharedViewModel.respondidas.contains(it) }
                if (guitarra != null) revelarGuitarra(guitarra)
            }
        }
        checkAvailability()
    }

    private fun createControls() {
        val parent = container?.parent as? ViewGroup ?: return

        val layer = FrameLayout(requireContext())

        val panel = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(Color.argb(190, 25, 30, 35))
        }

        statusText = TextView(requireContext()).apply {
            text = "Preparando visualização…"
            textSize = 13f
            setTextColor(Color.WHITE)
        }

        panel.addView(statusText)

        layer.addView(
            panel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                leftMargin = dp(12)
                rightMargin = dp(12)
                bottomMargin = dp(85)
            }
        )

        parent.addView(
            layer,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        overlay = layer

        // A camada fica acima do PreviewView/SceneView: assim recebe o gesto
        // mesmo quando a prévia da câmera consome os eventos de toque.
        layer.isClickable = true
        layer.setOnTouchListener { _, event ->
            // Com uma guitarra descoberta, os toques ficam livres para o SceneView
            // reconhecer arraste, rotação e escala do ModelNode.
            if (descobertaAtual != null) return@setOnTouchListener false
            if (sharedViewModel.jogoEncerrado.value == true) return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ultimoX = event.x
                    distanciaGesto = 0f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val anterior = ultimoX
                    if (anterior != null) {
                        val deslocamento = kotlin.math.abs(event.x - anterior)
                        registrarExploracao(deslocamento)
                    }
                    ultimoX = event.x
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ultimoX = null
                    true
                }
                else -> true
            }
        }

        parent.findViewById<View>(R.id.titleImage)?.bringToFront()
        parent.findViewById<View>(R.id.textExploracao)?.bringToFront()
        parent.findViewById<View>(R.id.textVidas)?.bringToFront()
        parent.findViewById<View>(R.id.textPontuacao)?.bringToFront()
        placeButton?.bringToFront()
    }

    /**
     * Identificação por características comuns de emuladores.
     * Por escolha deste aplicativo, eles iniciam sem ARCore.
     */
    private fun isEmulator(): Boolean {
        return Build.FINGERPRINT.startsWith("generic") ||
                Build.FINGERPRINT.startsWith("unknown") ||
                Build.MODEL.contains("google_sdk", ignoreCase = true) ||
                Build.MODEL.contains("Emulator", ignoreCase = true) ||
                Build.MODEL.contains(
                    "Android SDK built for",
                    ignoreCase = true
                ) ||
                Build.PRODUCT.contains("sdk", ignoreCase = true) ||
                Build.HARDWARE.contains("goldfish", ignoreCase = true) ||
                Build.HARDWARE.contains("ranchu", ignoreCase = true)
    }

    private fun checkAvailability() {
        availabilityJob?.cancel()

        // Não tenta iniciar ARCore no emulador.
        if (isEmulator()) {
            requestMode(useAr = false)
            return
        }

        val expected = generation
        var resolved = false

        availabilityJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(AVAILABILITY_TIMEOUT_MS)

            if (
                !resolved &&
                container != null &&
                expected == generation
            ) {
                resolved = true
                requestMode(useAr = false)
            }
        }

        try {
            ArCoreApk.getInstance()
                .checkAvailabilityAsync(requireContext()) { availability ->
                    activity?.runOnUiThread {
                        if (
                            !resolved &&
                            container != null &&
                            expected == generation
                        ) {
                            resolved = true
                            availabilityJob?.cancel()
                            availabilityJob = null

                            val installed =
                                availability ==
                                        ArCoreApk.Availability.SUPPORTED_INSTALLED

                            requestMode(useAr = installed)
                        }
                    }
                }
        } catch (_: Exception) {
            if (
                !resolved &&
                container != null &&
                expected == generation
            ) {
                resolved = true
                availabilityJob?.cancel()
                availabilityJob = null

                requestMode(useAr = false)
            }
        }
    }

    private fun requestMode(useAr: Boolean) {
        pendingAr = useAr

        val permitted = ContextCompat.checkSelfPermission(
            requireContext(),
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        when {
            !permitted -> {
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }

            useAr -> startAr()

            else -> startPreview(useCamera = true)
        }
    }

    private fun startAr() {
        val host = container ?: return

        clearScene()
        mode = Mode.AR

        val expected = generation

        statusText?.text = "Aponte para uma mesa ou para o chão."

        placeButton?.apply {
            text = "Posicionar"
            isEnabled = false
        }

        try {
            val ar = ARSceneView(requireContext())

            arView = ar
            sceneView = ar

            ar.configureSession { _, config ->
                config.planeFindingMode =
                    Config.PlaneFindingMode.HORIZONTAL

                config.lightEstimationMode =
                    Config.LightEstimationMode.DISABLED
            }

            ar.onSessionFailed = {
                host.post {
                    if (
                        container != null &&
                        expected == generation &&
                        mode == Mode.AR
                    ) {
                        startPreview(useCamera = true)
                    }
                }
            }

            ar.onSessionUpdated = { _, frame ->
                if (
                    expected == generation &&
                    mode == Mode.AR
                ) {
                    arTracking =
                        frame.camera.trackingState ==
                                TrackingState.TRACKING

                    if (anchorNode == null) {
                        placementHit =
                            if (
                                arTracking &&
                                ar.width > 0 &&
                                ar.height > 0
                            ) {
                                frame.hitTest(
                                    ar.width / 2f,
                                    ar.height / 2f
                                ).firstOrNull { hit ->
                                    val plane = hit.trackable as? Plane

                                    plane != null &&
                                            plane.type ==
                                            Plane.Type.HORIZONTAL_UPWARD_FACING &&
                                            plane.isPoseInPolygon(hit.hitPose)
                                }
                            } else {
                                null
                            }

                        val ready =
                            placementHit != null &&
                                    modelNode != null

                        placeButton?.isEnabled = ready

                        statusText?.text =
                            if (ready) {
                                "Superfície encontrada. Toque em Posicionar."
                            } else {
                                "Mova o aparelho devagar sobre uma superfície."
                            }
                    }
                }
            }

            ar.lifecycle = viewLifecycleOwner.lifecycle

            host.addView(ar, fullSize())

            startArWatchdog(expected)
            loadModel()

        } catch (_: Exception) {
            startPreview(useCamera = true)
        }
    }

    /**
     * Troca automaticamente quando o ARCore não consegue rastrear.
     * Conta somente o tempo em que a tela está em primeiro plano.
     * A ausência de uma superfície, sozinha, não provoca a troca.
     */
    private fun startArWatchdog(expected: Int) {
        arWatchdogJob?.cancel()

        arWatchdogJob = viewLifecycleOwner.lifecycleScope.launch {
            var withoutTrackingMs = 0L
            var lastTime = SystemClock.elapsedRealtime()

            while (isActive) {
                delay(500L)

                if (
                    container == null ||
                    expected != generation ||
                    mode != Mode.AR
                ) {
                    return@launch
                }

                val now = SystemClock.elapsedRealtime()
                val elapsed = now - lastTime
                lastTime = now

                val resumed = viewLifecycleOwner.lifecycle
                    .currentState.isAtLeast(Lifecycle.State.RESUMED)

                if (!resumed || arTracking) {
                    withoutTrackingMs = 0L
                } else {
                    withoutTrackingMs += elapsed
                }

                if (withoutTrackingMs >= AR_TIMEOUT_MS) {
                    startPreview(useCamera = true)
                    return@launch
                }
            }
        }
    }

    private fun startPreview(useCamera: Boolean) {
        val host = container ?: return

        clearScene()

        mode = if (useCamera) Mode.CAMERA else Mode.STATIC

        placeButton?.apply {
            text = "Centralizar"
            isEnabled = false
        }

        statusText?.text = if (useCamera) {
            "Modelo sobre a câmera, sem fixação no ambiente."
        } else {
            "Visualização 3D sem câmera."
        }

        host.setBackgroundColor(Color.rgb(45, 55, 65))

        val cameraView = if (useCamera) {
            PreviewView(requireContext()).apply {
                implementationMode =
                    PreviewView.ImplementationMode.COMPATIBLE

                scaleType = PreviewView.ScaleType.FILL_CENTER

                host.addView(this, fullSize())
            }
        } else {
            null
        }

        try {
            val scene = SceneView(
                context = requireContext(),
                isOpaque = !useCamera
            )

            scene.lifecycle = viewLifecycleOwner.lifecycle
            scene.cameraNode.position = Position(0f, 0f, 3f)
            scene.cameraNode.lookAt(Position(0f, 0f, 0f))

            sceneView = scene

            host.addView(scene, fullSize())

            loadModel()

            if (cameraView != null) {
                openCamera(cameraView)
            }
        } catch (_: Exception) {
            statusText?.text = "Não foi possível iniciar a cena 3D."
        }
    }

    private fun openCamera(previewView: PreviewView) {
        val context = context ?: return

        val expected = generation
        val owner = viewLifecycleOwner

        // O prazo também cobre a obtenção do CameraProvider.
        startCameraWatchdog(expected)

        try {
            val future = ProcessCameraProvider.getInstance(context)

            future.addListener({
                if (
                    container == null ||
                    expected != generation ||
                    mode != Mode.CAMERA
                ) {
                    return@addListener
                }

                try {
                    val provider = future.get()

                    val selector = when {
                        provider.hasCamera(
                            CameraSelector.DEFAULT_BACK_CAMERA
                        ) -> CameraSelector.DEFAULT_BACK_CAMERA

                        provider.hasCamera(
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        ) -> CameraSelector.DEFAULT_FRONT_CAMERA

                        else -> {
                            startPreview(useCamera = false)
                            return@addListener
                        }
                    }

                    val preview = Preview.Builder().build()

                    preview.setSurfaceProvider(
                        previewView.surfaceProvider
                    )

                    cameraProvider = provider
                    cameraPreview = preview

                    previewView.previewStreamState.observe(owner) { state ->
                        if (
                            expected == generation &&
                            mode == Mode.CAMERA
                        ) {
                            cameraStreaming =
                                state == PreviewView.StreamState.STREAMING
                        }
                    }

                    provider.bindToLifecycle(
                        owner,
                        selector,
                        preview
                    )

                } catch (_: Exception) {
                    if (
                        expected == generation &&
                        container != null
                    ) {
                        startPreview(useCamera = false)
                    }
                }
            }, ContextCompat.getMainExecutor(context))

        } catch (_: Exception) {
            if (
                expected == generation &&
                container != null
            ) {
                startPreview(useCamera = false)
            }
        }
    }

    private fun startCameraWatchdog(expected: Int) {
        cameraWatchdogJob?.cancel()

        cameraWatchdogJob = viewLifecycleOwner.lifecycleScope.launch {
            var withoutCameraMs = 0L
            var lastTime = SystemClock.elapsedRealtime()

            while (isActive) {
                delay(500L)

                if (
                    container == null ||
                    expected != generation ||
                    mode != Mode.CAMERA
                ) {
                    return@launch
                }

                val now = SystemClock.elapsedRealtime()
                val elapsed = now - lastTime
                lastTime = now

                val resumed = viewLifecycleOwner.lifecycle
                    .currentState.isAtLeast(Lifecycle.State.RESUMED)

                if (!resumed || cameraStreaming) {
                    withoutCameraMs = 0L
                } else {
                    withoutCameraMs += elapsed
                }

                if (withoutCameraMs >= CAMERA_TIMEOUT_MS) {
                    startPreview(useCamera = false)
                    return@launch
                }
            }
        }
    }

    private fun loadModel() {
        // Mantém a câmera sem guitarra na inicialização.
        if (descobertaAtual == null) {
            removeModel()
            placeButton?.isEnabled = false
            return
        }

        val scene = sceneView ?: return
        val location = modelLocation(currentModelFile)

        if (location == null) {
            statusText?.text =
                "Modelo não encontrado: $currentModelFile"

            placeButton?.isEnabled = false
            return
        }

        loadJob?.cancel()
        removeModel()

        val expected = generation
        val expectedModel = ++modelGeneration
        val isAr = mode == Mode.AR
        val fileName = currentModelFile

        placeButton?.isEnabled = false

        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val instance =
                    scene.modelLoader.loadModelInstance(location)

                if (
                    expected != generation ||
                    expectedModel != modelGeneration ||
                    sceneView !== scene
                ) {
                    return@launch
                }

                if (instance == null) {
                    statusText?.text = "Não foi possível abrir o modelo."
                    return@launch
                }

                val node = ModelNode(
                    modelInstance = instance,
                    scaleToUnits = if (isAr) 0.5f else 1.5f,
                    centerOrigin = Position(0f, 0f, 0f)
                )

                node.isEditable = true
                modelNode = node

                if (!isAr) {
                    scene.addChildNode(node)
                    placeButton?.isEnabled = true
                }

            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (
                    expected == generation &&
                    expectedModel == modelGeneration
                ) {
                    statusText?.text =
                        "Erro ao carregar: $fileName"
                }
            }
        }
    }

    private fun placeModel() {
        val ar = arView ?: return

        if (anchorNode != null) {
            loadModel()
            return
        }

        val hit = placementHit ?: return
        val model = modelNode ?: return

        try {
            val anchor = AnchorNode(
                engine = ar.engine,
                anchor = hit.createAnchor()
            )

            anchor.addChildNode(model)
            ar.addChildNode(anchor)

            anchorNode = anchor
            placementHit = null

            placeButton?.apply {
                text = "Reposicionar"
                isEnabled = true
            }

            statusText?.text = "Objeto posicionado no ambiente."

        } catch (_: Exception) {
            statusText?.text =
                "Não foi possível posicionar. Tente outra superfície."
        }
    }

    private fun registrarExploracao(pixels: Float) {
        if (descobertaAtual != null || sharedViewModel.jogoEncerrado.value == true) return
        distanciaGesto += pixels
        val largura = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        // Um deslize curto já deve contar como exploração (35% da largura).
        val progresso = (distanciaGesto / (largura * 0.35f)).coerceIn(0f, 1f)
        textoExploracao.text = "Explore deslizando o dedo: ${(progresso * 100).toInt()}%"
        if (progresso >= 1f) {
            distanciaGesto = 0f
            // As guitarras podem reaparecer mesmo depois de responder ao quiz.
            val disponiveis = guitarras.filter { modelLocation(it) != null }
            if (disponiveis.isNotEmpty()) revelarGuitarra(disponiveis.random())
            else textoExploracao.text = "Todas as guitarras já foram investigadas."
        }
    }

    private fun revelarGuitarra(arquivo: String) {
        if (modelLocation(arquivo) == null) return
        descobertaAtual = arquivo
        buscarOutraButton.visibility = View.GONE
        investigarButton.visibility = View.VISIBLE
        investigarButton.isEnabled = true
        (overlay as? View)?.let { camada ->
            camada.isClickable = false
            camada.setOnTouchListener(null)
        }
        currentModelFile = arquivo
        sharedViewModel.selectModel(arquivo)
        loadModel()
        textoExploracao.text = "Guitarra encontrada! Arraste, gire ou redimensione o modelo. Toque em Investigar para responder."
        investigarButton.bringToFront()
        buscarOutraButton.bringToFront()
    }

    private fun abrirQuiz() {
        if (quizAberto || sharedViewModel.jogoEncerrado.value == true) return
        val arquivo = descobertaAtual ?: return
        val pergunta = perguntas[arquivo] ?: return
        quizAberto = true
        val conteudo = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            val margem = dp(20)
            setPadding(margem, margem / 2, margem, margem)
        }
        conteudo.addView(TextView(requireContext()).apply {
            text = "Qual música foi escrita ou coescrita por este guitarrista?"
            textSize = 16f
            setTextColor(Color.BLACK)
            setPadding(0, 0, 0, dp(12))
        })
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle("Quiz: ${pergunta.musico}")
            .setView(conteudo)
            .setCancelable(false)
            .create()
        pergunta.opcoes.forEach { opcao ->
            conteudo.addView(Button(requireContext()).apply {
                text = opcao
                isAllCaps = false
                setOnClickListener {
                    dialog.dismiss()
                    processarRespostaQuiz(arquivo, pergunta, opcao)
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4); bottomMargin = dp(4) })
        }
        dialog.setOnCancelListener { quizAberto = false }
        dialog.show()
    }

    private fun processarRespostaQuiz(arquivo: String, pergunta: Pergunta, opcao: String) {
        quizAberto = false
        val correta = opcao == pergunta.correta
        sharedViewModel.registrarResposta(arquivo, correta)
        if (correta) {
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 75)
                tone.startTone(ToneGenerator.TONE_PROP_ACK, 250)
                container?.postDelayed({ tone.release() }, 400)
            }
            Toast.makeText(requireContext(), "Resposta correta! +10 pontos", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(requireContext(), "Incorreto! Era: ${pergunta.correta}", Toast.LENGTH_LONG).show()
        }
        // Mantém a guitarra na cena após a resposta para o jogador poder manipulá-la.
        // A próxima busca só começa quando o botão for pressionado.
        investigarButton.visibility = View.GONE
        if (sharedViewModel.jogoEncerrado.value != true) {
            buscarOutraButton.visibility = View.VISIBLE
            textoExploracao.text = if (correta) {
                "Resposta correta! Você pode mexer na guitarra ou procurar outra."
            } else {
                "Resposta incorreta. Você pode observar a guitarra ou procurar outra."
            }
            buscarOutraButton.bringToFront()
        }
    }

    private fun iniciarNovaBusca() {
        if (sharedViewModel.jogoEncerrado.value == true) return

        // Remove o modelo atual e libera novamente a camada de exploração.
        removeModel()
        descobertaAtual = null
        distanciaGesto = 0f
        ultimoX = null
        investigarButton.visibility = View.GONE
        buscarOutraButton.visibility = View.GONE

        (overlay as? View)?.let { camada ->
            camada.isClickable = true
            camada.setOnTouchListener { _, event ->
                if (sharedViewModel.jogoEncerrado.value == true) return@setOnTouchListener true
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        ultimoX = event.x
                        distanciaGesto = 0f
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val anterior = ultimoX
                        if (anterior != null) {
                            registrarExploracao(kotlin.math.abs(event.x - anterior))
                        }
                        ultimoX = event.x
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        ultimoX = null
                        true
                    }
                    else -> true
                }
            }
        }

        placeButton?.apply {
            text = if (mode == Mode.AR) "Posicionar" else "Centralizar"
            isEnabled = false
        }
        textoExploracao.text = "Deslize o dedo para iniciar uma nova busca."
    }

    private fun encerrarJogo(motivo: String) {
        if (!isAdded || activity?.isFinishing == true) return
        val intent = Intent(requireContext(), GameOverActivity::class.java)
            .putExtra("motivo", motivo)
            .putExtra("pontos", sharedViewModel.pontuacao.value ?: 0)
        startActivity(intent)
        requireActivity().finish()
    }

    private fun modelLocation(fileName: String): String? {
        val context = context ?: return null

        try {
            context.assets.open(fileName).use { }
            return fileName
        } catch (_: Exception) {
            // Procura no armazenamento interno.
        }

        val file = File(context.filesDir, fileName)

        return if (file.isFile) {
            Uri.fromFile(file).toString()
        } else {
            null
        }
    }

    private fun removeModel() {
        val scene = sceneView

        modelNode?.let { model ->
            runCatching {
                anchorNode?.removeChildNode(model)
                scene?.removeChildNode(model)
                model.destroy()
            }
        }

        modelNode = null

        anchorNode?.let { anchor ->
            runCatching {
                scene?.removeChildNode(anchor)
                anchor.anchor.detach()
                anchor.destroy()
            }
        }

        anchorNode = null
        placementHit = null

        if (mode == Mode.AR) {
            placeButton?.text = "Posicionar"
        }
    }

    private fun clearScene() {
        generation++
        modelGeneration++

        arWatchdogJob?.cancel()
        arWatchdogJob = null

        cameraWatchdogJob?.cancel()
        cameraWatchdogJob = null

        loadJob?.cancel()
        loadJob = null

        cameraPreview?.let { preview ->
            runCatching {
                cameraProvider?.unbind(preview)
            }
        }

        cameraPreview = null
        cameraProvider = null

        arTracking = false
        cameraStreaming = false

        removeModel()

        sceneView?.let { scene ->
            runCatching {
                scene.lifecycle = null
                scene.destroy()
            }
        }

        sceneView = null
        arView = null

        container?.removeAllViews()
    }

    private fun fullSize() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    override fun onDestroyView() {
        availabilityJob?.cancel()
        availabilityJob = null

        clearScene()

        overlay?.let {
            (it.parent as? ViewGroup)?.removeView(it)
        }

        overlay = null
        statusText = null
        placeButton = null
        container = null

        pendingAr = false
        mode = Mode.CHECKING

        super.onDestroyView()
    }
}