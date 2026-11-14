package org.sparkorg.sparkorg.ui.forum

import android.content.DialogInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.fragment.app.DialogFragment
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.ForumException
import org.sparkorg.sparkorg.data.ForumRepository
import org.sparkorg.sparkorg.databinding.DialogForumLoginBinding
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Forum sign-in dialog.
 *
 * Credentials are sent to `POST /api/token` over HTTPS. The password exists
 * only in this dialog's EditText and the request body; it is never persisted
 * or logged. Only the returned Flarum token is stored (by [ForumRepository]).
 */
class ForumLoginDialogFragment : DialogFragment() {

    private var _binding: DialogForumLoginBinding? = null
    private val binding get() = _binding!!

    private var networkExecutor: ExecutorService? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var busy = false
    private var resultSent = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, 0)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogForumLoginBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        networkExecutor = Executors.newSingleThreadExecutor()
        binding.buttonForumLoginCancel.setOnClickListener { dismiss() }
        binding.buttonForumLoginSubmit.setOnClickListener { submit() }
        binding.inputForumLoginPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else {
                false
            }
        }
    }

    // See ForumComposeDialogFragment: the deprecated resize flag remains the
    // reliable way to keep dialog fields above the keyboard on this API range.
    @Suppress("DEPRECATION")
    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun submit() {
        if (busy || _binding == null) return
        val identification = binding.inputForumLoginId.text?.toString().orEmpty().trim()
        val password = binding.inputForumLoginPassword.text?.toString().orEmpty()
        if (identification.isBlank() || password.isBlank()) {
            showError(getString(R.string.forum_login_missing))
            return
        }

        val context = requireContext().applicationContext
        setBusy(true)
        showError(null)
        networkExecutor?.execute {
            try {
                ForumRepository.login(context, identification, password)
                postToView {
                    if (_binding == null || !isAdded) return@postToView
                    // Drop the password from the view before the dialog closes.
                    binding.inputForumLoginPassword.text?.clear()
                    resultSent = true
                    parentFragmentManager.setFragmentResult(
                        REQUEST_KEY,
                        Bundle().apply { putBoolean(RESULT_SUCCESS, true) }
                    )
                    dismissAllowingStateLoss()
                }
            } catch (e: ForumException) {
                postToView {
                    if (_binding == null) return@postToView
                    setBusy(false)
                    showError(
                        getString(
                            when {
                                e.status == ForumException.LOCAL_FAILURE ->
                                    R.string.forum_login_storage_failed
                                e.status in 400..499 -> R.string.forum_login_failed
                                else -> R.string.forum_login_unreachable
                            }
                        )
                    )
                }
            } catch (e: Exception) {
                postToView {
                    if (_binding == null) return@postToView
                    setBusy(false)
                    showError(getString(R.string.forum_login_unreachable))
                }
            }
        }
    }

    private fun setBusy(value: Boolean) {
        if (_binding == null) return
        busy = value
        isCancelable = !value
        binding.inputForumLoginId.isEnabled = !value
        binding.inputForumLoginPassword.isEnabled = !value
        binding.buttonForumLoginSubmit.isEnabled = !value
        binding.buttonForumLoginCancel.isEnabled = !value
        binding.progressForumLogin.visibility =
            if (value) View.VISIBLE else View.GONE
    }

    private fun showError(message: String?) {
        if (_binding == null) return
        binding.textForumLoginError.text = message.orEmpty()
        binding.textForumLoginError.visibility =
            if (message.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private fun postToView(block: () -> Unit) {
        mainHandler.post { if (_binding != null) block() }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        // Do not leave the password in a detached view hierarchy.
        _binding?.inputForumLoginPassword?.text?.clear()
        if (!resultSent && isAdded) {
            resultSent = true
            parentFragmentManager.setFragmentResult(
                REQUEST_KEY,
                Bundle().apply { putBoolean(RESULT_SUCCESS, false) }
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mainHandler.removeCallbacksAndMessages(null)
        networkExecutor?.shutdownNow()
        networkExecutor = null
        _binding?.inputForumLoginPassword?.text?.clear()
        _binding = null
    }

    companion object {
        const val REQUEST_KEY = "forum_login_request"
        const val RESULT_SUCCESS = "forum_login_success"
        const val TAG = "ForumLoginDialog"
    }
}
