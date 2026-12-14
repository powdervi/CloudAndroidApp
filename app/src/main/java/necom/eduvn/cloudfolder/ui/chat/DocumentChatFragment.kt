package necom.eduvn.cloudfolder.ui.chat
import necom.eduvn.cloudfolder.security.consent

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import necom.eduvn.cloudfolder.R
import necom.eduvn.cloudfolder.databinding.FragmentDocumentChatBinding
import necom.eduvn.cloudfolder.ui.common.FileVisuals
import necom.eduvn.cloudfolder.ui.common.Motion

// Màn hình hỏi đáp với AI về nội dung một tệp; logic nằm ở DocumentChatViewModel.
@AndroidEntryPoint
class DocumentChatFragment : Fragment() {

    private var _binding: FragmentDocumentChatBinding? = null
    private val binding get() = _binding!!
    private val viewModel: DocumentChatViewModel by viewModels()
    private val adapter = ChatMessageAdapter()

    private var summaryExpanded = true
    // "AI đang trả lời…": icon nhấp nháy.
    private var typingPulse: ValueAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.sharedAxisX(this)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentDocumentChatBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!viewModel.accepted) consent("Hỏi và tóm tắt với AI", { findNavController().popBackStack() }) {
            viewModel.prepare()
        }
        binding.btnBack.setOnClickListener { findNavController().popBackStack() }
        binding.recyclerMessages.layoutManager = LinearLayoutManager(requireContext()).apply { stackFromEnd = true }
        binding.recyclerMessages.adapter = adapter
        binding.btnSend.setOnClickListener { sendQuestion() }
        binding.summaryHeader.setOnClickListener {
            summaryExpanded = !summaryExpanded
            render(viewModel.uiState.value)
        }
        binding.chipSuggestions.children.filterIsInstance<Chip>().forEach { chip ->
            chip.setOnClickListener { viewModel.ask(chip.text.toString()) }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect(::render)
            }
        }
    }

    private fun render(state: DocumentChatUiState) {
        binding.tvFileName.text = state.fileName
        FileVisuals.bindTile(binding.tvType, state.fileName, state.mimeType)
        binding.preparingView.isVisible = state.isPreparing

        // Khối tóm tắt: hiện khi đã có bản tóm tắt hoặc đang tạo.
        binding.summaryBlock.isVisible = state.summary != null || state.isSummarizing
        binding.progressSummary.isVisible = state.isSummarizing
        binding.tvSummary.isVisible = summaryExpanded || state.isSummarizing
        binding.tvSummary.text = state.summary ?: "Đang tóm tắt tài liệu…"
        binding.imgSummaryToggle.setImageResource(if (summaryExpanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more)

        binding.tvDocStatus.text = when {
            state.isPreparing -> "Đang đọc tài liệu…"
            state.canAsk -> "Đã đọc xong tài liệu"
            else -> "Không đọc được tài liệu"
        }
        binding.tvDocStatus.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (state.canAsk) R.drawable.ic_check_small else 0, 0, 0, 0
        )

        renderTyping(state.isAnswering)
        // Gợi ý chỉ hiện trước câu hỏi đầu tiên.
        binding.suggestionsScroll.isVisible = state.canAsk && state.messages.none { it.fromUser } && !state.isAnswering
        val canSend = state.canAsk && !state.isAnswering
        binding.btnSend.isEnabled = canSend
        binding.edtQuestion.isEnabled = state.canAsk

        val hadNewMessages = state.messages.size != adapter.itemCount
        adapter.submitList(state.messages) {
            // Có tin nhắn mới thì cuộn xuống cuối.
            if (hadNewMessages && state.messages.isNotEmpty()) {
                _binding?.recyclerMessages?.scrollToPosition(state.messages.lastIndex)
            }
        }
    }

    private fun renderTyping(answering: Boolean) {
        binding.tvTyping.isVisible = answering
        if (answering && typingPulse == null) {
            typingPulse = ObjectAnimator.ofFloat(binding.tvTyping, View.ALPHA, 1f, 0.4f).apply {
                duration = 900
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        } else if (!answering) {
            typingPulse?.cancel()
            typingPulse = null
            binding.tvTyping.alpha = 1f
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
        typingPulse?.cancel()
        typingPulse = null
        _binding = null
    }
}
