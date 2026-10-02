package org.sparkorg.sparkorg

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import org.sparkorg.sparkorg.data.AccountRepository
import org.sparkorg.sparkorg.data.AccountRepository.Account
import org.sparkorg.sparkorg.data.AccountRepository.Kind
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.SignInResult
import org.sparkorg.sparkorg.databinding.FragmentAccountBinding
import java.util.concurrent.Executors

/**
 * Shows a single account and lets the user sign it in or out.
 *
 * One instance is created per account tab by [AccountActivity]. The account is
 * looked up by id in [AccountRepository], so the fragment survives being
 * recreated by the framework.
 *
 * The credential form stays collapsed until the user asks to sign in: autofill
 * services only offer to save credentials when they can see an explicit submit
 * step, so the form is revealed on demand and committed with its own button.
 */
class AccountFragment : Fragment() {

    private var _binding: FragmentAccountBinding? = null
    private val binding get() = _binding!!

    /** Id of the account shown by this instance. Set in [newInstance]. */
    private var accountId: String? = null

    /** True while a request is in flight, so repeated taps are ignored. */
    private var busy = false

    /**
     * Single worker for the blocking account calls.
     *
     * The repository performs network I/O, which must never run on the main
     * thread; the executor is shut down with the fragment.
     */
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        accountId = arguments?.getString(ARG_ACCOUNT_ID)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAccountBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val account = AccountRepository.getAccounts().firstOrNull { it.id == accountId }
        if (account == null) {
            // The account list changed under us: show the empty state instead
            // of a blank card.
            binding.textAccountName.setText(R.string.account_empty)
            binding.buttonAccountAction.visibility = View.GONE
            binding.buttonAccountAdd.visibility = View.GONE
            binding.groupAccountForm.visibility = View.GONE
            return
        }

        binding.textAccountName.text = account.displayName
        binding.textAccountKind.text = getString(kindLabel(account.kind))
        binding.textAccountEndpoint.text = account.endpoint

        binding.buttonAccountAction.setOnClickListener {
            if (AccountRepository.isSignedIn(requireContext(), account.id)) {
                signOut(account)
            } else {
                showForm()
            }
        }
        binding.buttonAccountSubmit.setOnClickListener { submit(account) }
        binding.buttonAccountCancel.setOnClickListener { hideForm() }

        // Account management is not implemented yet: keep the entry point
        // visible but inert so the screen does not look unfinished.
        binding.buttonAccountAdd.setOnClickListener { /* TODO: add account */ }

        renderState(account)
    }

    /** Reveals the credential form so the user can type and submit. */
    private fun showForm() {
        if (busy) return
        showError(null)
        binding.groupAccountForm.visibility = View.VISIBLE
    }

    /** Collapses the form again, discarding anything typed into it. */
    private fun hideForm() {
        if (busy) return
        clearCredentials()
        showError(null)
        binding.groupAccountForm.visibility = View.GONE
    }

    /**
     * Validates the typed credentials and hands them to the repository.
     *
     * The repository call blocks on network I/O, so it runs on the worker
     * thread; its result decides whether the form is closed or kept open with
     * an error message.
     */
    private fun submit(account: Account) {
        if (busy) return

        val username = binding.inputAccountUsername.text?.toString().orEmpty().trim()
        val password = binding.inputAccountPassword.text?.toString().orEmpty()
        if (username.isEmpty() || password.isEmpty()) {
            showError(R.string.account_error_empty_credentials)
            return
        }

        setBusy(true)
        showError(null)
        val context = requireContext().applicationContext
        io.execute {
            val result = AccountRepository.signIn(context, account.id, username, password)
            AppLog.d(TAG, "Sign-in for account=${account.id} -> ${result::class.java.simpleName}")
            postToView {
                setBusy(false)
                // The password is consumed either way: never keep it in memory.
                clearCredentials()
                if (result is SignInResult.Success) {
                    binding.groupAccountForm.visibility = View.GONE
                } else {
                    showError(errorMessage(result))
                }
                renderState(account)
            }
        }
    }

    /** Signs the account out, invalidating the session on the server first. */
    private fun signOut(account: Account) {
        if (busy) return
        setBusy(true)
        val context = requireContext().applicationContext
        io.execute {
            AccountRepository.signOut(context, account.id)
            postToView {
                setBusy(false)
                renderState(account)
            }
        }
    }

    /**
     * Runs [block] on the main thread only while the view is still alive.
     *
     * A rotation or a tab switch can destroy the view while the worker is still
     * running; the result is then simply dropped.
     */
    private fun postToView(block: () -> Unit) {
        val root = _binding?.root ?: return
        root.post {
            if (_binding != null) block()
        }
    }

    /** Blocks input while a request is in flight. */
    private fun setBusy(value: Boolean) {
        if (_binding == null) return
        busy = value
        binding.buttonAccountAction.isEnabled = !value
        binding.buttonAccountSubmit.isEnabled = !value
        binding.buttonAccountCancel.isEnabled = !value
        binding.inputAccountUsername.isEnabled = !value
        binding.inputAccountPassword.isEnabled = !value
    }

    /** Shows an inline error under the form, or hides the row when null. */
    private fun showError(messageRes: Int?) {
        if (_binding == null) return
        binding.textAccountError.visibility = if (messageRes == null) View.GONE else View.VISIBLE
        if (messageRes != null) binding.textAccountError.setText(messageRes)
    }

    /** Clears the password as soon as it has been consumed. */
    private fun clearCredentials() {
        if (_binding == null) return
        binding.inputAccountPassword.text = null
    }

    /** Maps a failed sign-in to its localized message. */
    private fun errorMessage(result: SignInResult): Int = when (result) {
        is SignInResult.Failure -> when (result.kind) {
            SignInResult.FailureKind.INVALID_CREDENTIALS -> R.string.account_error_invalid_credentials
            SignInResult.FailureKind.PASSWORD_LOGIN_DISABLED -> R.string.account_error_password_login_disabled
            SignInResult.FailureKind.TWO_FACTOR_REQUIRED -> R.string.account_error_two_factor_required
            SignInResult.FailureKind.UNREACHABLE -> R.string.account_error_unreachable
        }
        // Success never reaches the error row; keep the mapping total anyway.
        is SignInResult.Success -> R.string.account_error_unreachable
    }

    /** Refreshes the signed-in label and the action button caption. */
    private fun renderState(account: Account) {
        if (_binding == null) return
        val signedIn = AccountRepository.isSignedIn(requireContext(), account.id)
        binding.textAccountState.text = if (signedIn) {
            account.displayName
        } else {
            getString(R.string.account_name_unknown)
        }
        binding.buttonAccountAction.setText(
            if (signedIn) R.string.account_sign_out else R.string.account_sign_in
        )
        // The credential form is only useful while signed out; keeping it in
        // the hierarchy (instead of removing it) lets autofill find it again
        // after a sign-out. A signed-in account never shows it.
        if (signedIn) {
            binding.groupAccountForm.visibility = View.GONE
        }
    }

    /** Maps an account kind to its localized label. */
    private fun kindLabel(kind: Kind): Int = when (kind) {
        Kind.HOME -> R.string.account_kind_home
        Kind.STATUS -> R.string.account_kind_status
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    companion object {
        private const val TAG = "AccountFragment"

        private const val ARG_ACCOUNT_ID = "account_id"

        /** Creates a fragment bound to the account with the given [id]. */
        fun newInstance(id: String): AccountFragment = AccountFragment().apply {
            arguments = Bundle().apply { putString(ARG_ACCOUNT_ID, id) }
        }
    }
}
