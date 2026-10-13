package necom.eduvn.cloudfolder.ui.chat

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.databinding.FragmentDocumentChatBinding
import necom.eduvn.cloudfolder.ui.common.Motion

// Màn hình hỏi đáp với AI về nội dung một file; logic nằm ở DocumentChatViewModel.
@AndroidEntryPoint
class DocumentChatFragment : Fragment() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.sharedAxisX(this)
    }

    private var _binding: FragmentDocumentChatBinding? = null
    private val binding get() = _binding!!
    private val viewModel: DocumentChatViewModel by viewModels()
    private val adapter = ChatMessageAdapter()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentDocumentChatBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.btnBack.setOnClickListener { findNavController().popBackStack() }
        binding.recyclerMessages.layoutManager = LinearLayoutManager(requireContext()).apply { stackFromEnd = true }
        binding.recyclerMessages.adapter = adapter
        binding.btnSend.setOnClickListener { sendQuestion() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect(::render)
            }
        }
    }

    private fun render(state: DocumentChatUiState) {
        binding.tvFileName.text = state.fileName
        binding.preparingView.visibility = if (state.isPreparing) View.VISIBLE else View.GONE
        binding.tvTyping.visibility = if (state.isAnswering) View.VISIBLE else View.GONE
        val canSend = state.canAsk && !state.isAnswering
        binding.btnSend.isEnabled = canSend
        binding.edtQuestion.isEnabled = state.canAsk

        val hadNewMessages = state.messages.size != adapter.itemCount
        adapter.submitList(state.messages) {
            // Có tin nhắn mới thì cuộn xuống cuối.
            if (hadNewMessages && state.messages.isNotEmpty()) {
                binding.recyclerMessages.scrollToPosition(state.messages.lastIndex)
            }
        }
    }

    private fun sendQuestion() {
        val question = binding.edtQuestion.text?.toString().orEmpty()
        if (question.isBlank()) return
        viewModel.ask(question)
        binding.edtQuestion.text?.clear()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
