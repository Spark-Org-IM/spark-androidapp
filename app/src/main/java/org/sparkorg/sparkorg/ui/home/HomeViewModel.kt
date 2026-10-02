package org.sparkorg.sparkorg.ui.home

import androidx.lifecycle.ViewModel

/**
 * Home screen state holder.
 *
 * The current home screen is fully static (content mirrors the website and
 * lives in [HomeContent]), so there is nothing to load yet. The class is kept
 * as the scope for future dynamic content instead of being deleted.
 */
class HomeViewModel : ViewModel()
