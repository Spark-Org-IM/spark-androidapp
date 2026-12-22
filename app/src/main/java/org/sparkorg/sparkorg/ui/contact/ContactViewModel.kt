package org.sparkorg.sparkorg.ui.contact

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel

/**
 * Holds the contact list state for [ContactFragment].
 */
class ContactViewModel : ViewModel() {

    private val _items = MutableLiveData<List<ContactItem>>()
    val items: LiveData<List<ContactItem>> = _items

    private val _loading = MutableLiveData(false)
    val loading: LiveData<Boolean> = _loading

    fun setLoading(loading: Boolean) {
        _loading.value = loading
    }

    fun setItems(items: List<ContactItem>) {
        _items.value = items
    }
}

/** Presentation model for one contact row. */
data class ContactItem(
    val slug: String,
    val name: String,
    val title: String,
    /** Absolute avatar URL of the linked account, when known. */
    val avatarUrl: String? = null
)