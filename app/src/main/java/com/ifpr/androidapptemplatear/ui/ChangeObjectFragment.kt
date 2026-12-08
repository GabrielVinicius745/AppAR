package com.ifpr.androidapptemplatear.ui

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.findNavController
import com.ifpr.androidapptemplatear.R

class ChangeObjectFragment : Fragment() {

    private lateinit var sharedViewModel: SharedModelViewModel

    // A lista do jogo contém exclusivamente as três guitarras.
    private val guitarras = listOf(
        "angus_sg.glb" to "SG — Angus Young",
        "ibanez_jem_guitar.glb" to "Ibanez JEM — Steve Vai",
        "jimR_jazzmaster.glb" to "Jazzmaster — Jim Root"
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_changeobject, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        sharedViewModel =
            ViewModelProvider(requireActivity())[SharedModelViewModel::class.java]
        carregarModelos()
    }

    private fun carregarModelos() {
        val container = view.findViewById<LinearLayout>(R.id.categoryContainer)
        container.removeAllViews()

        val modelosDisponiveis = guitarras.filter { (arquivo, _) ->
            runCatching { requireContext().assets.open(arquivo).use {} }.isSuccess
        }

        if (modelosDisponiveis.isEmpty()) {
            Toast.makeText(
                requireContext(),
                "Nenhuma das três guitarras foi encontrada nos assets.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val titulo = TextView(requireContext()).apply {
            text = "Guitarras disponíveis"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            setPadding(0, 24, 0, 16)
        }
        container.addView(titulo)

        modelosDisponiveis.forEach { (arquivo, nomeModelo) ->
            val itemLayout = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 12, 0, 12)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val nome = TextView(requireContext()).apply {
                text = nomeModelo
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(Color.DKGRAY)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }

            val botao = Button(requireContext()).apply {
                text = "Exibir"
                setOnClickListener {
                    sharedViewModel.selectModel(arquivo)
                    findNavController().navigate(R.id.navigation_camera)
                }
            }

            itemLayout.addView(nome)
            itemLayout.addView(botao)
            container.addView(itemLayout)

            val divisor = View(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1
                ).apply {
                    topMargin = 4
                    bottomMargin = 4
                }
                setBackgroundColor(Color.LTGRAY)
            }
            container.addView(divisor)
        }
    }
}
