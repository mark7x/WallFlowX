package com.ammar.wallflow.ui.sites

import com.ammar.wallflow.sites.SiteRenderedCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ammar.wallflow.sites.SiteItem
import com.ammar.wallflow.sites.SiteGrabber
import com.ammar.wallflow.sites.SiteProfile
import com.ammar.wallflow.sites.SiteProfileStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BrowseState(
    val items: List<SiteItem> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val suggestions: List<String> = emptyList(),
)

@HiltViewModel
class SiteDetailViewModel @Inject constructor(
    private val store: SiteProfileStore,
    private val grabber: SiteGrabber,
    private val renderedCache: SiteRenderedCache,
    private val siteFeed: com.ammar.wallflow.sites.SiteFeed,
) : ViewModel() {
    private val _profile = MutableStateFlow<SiteProfile?>(null)
    val profile: StateFlow<SiteProfile?> = _profile.asStateFlow()

    private val _state = MutableStateFlow(BrowseState())
    val state: StateFlow<BrowseState> = _state.asStateFlow()

    private var query = ""
    private var page = 1
    private var job: Job? = null

    fun setBlockThirdParty(enabled: Boolean) {
        viewModelScope.launch {
            val current = _profile.value ?: return@launch
            val updated = current.copy(blockThirdParty = enabled)
            store.save(updated)
            _profile.value = updated
        }
    }

    fun setHiddenLoadMore(enabled: Boolean) {
        viewModelScope.launch {
            val current = _profile.value ?: return@launch
            val updated = current.copy(hiddenLoadMore = enabled)
            store.save(updated)
            _profile.value = updated
        }
    }

    fun load(id: String) {
        viewModelScope.launch {
            val loaded = store.get(id)
            _profile.value = loaded
            // Start with the site's newest posts, not what was saved earlier.
            if (loaded != null && loaded.canBrowse && _state.value.items.isEmpty()) {
                query = ""
                page = 1
                fetch(replace = true)
            }
        }
    }

    fun onQueryChange(text: String) {
        query = text
        val lastWord = text.substringAfterLast(' ')
        _state.update { it.copy(suggestions = _profile.value?.suggestTags(lastWord).orEmpty()) }
    }

    fun search(text: String) {
        query = text.trim()
        page = 1
        fetch(replace = true)
    }

    fun loadMore() {
        val current = _state.value
        if (current.loading || current.items.isEmpty()) return
        page++
        fetch(replace = false)
    }

    private fun fetch(replace: Boolean) {
        val current = _profile.value ?: return
        job?.cancel()
        job = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            // Same as the home feed: a fresh first page, then more by clicking Next or reading page links.
            val result = if (replace) {
                siteFeed.refresh(current, query)
            } else {
                siteFeed.loadMore(current, query, page)
                Result.success(siteFeed.saved(current.id, query))
            }
            _state.update { s ->
                result.fold(
                    onSuccess = { items ->
                        s.copy(
                            loading = false,
                            items = items,
                            suggestions = emptyList(),
                        )
                    },
                    onFailure = { error ->
                        s.copy(
                            loading = false,
                            error = error.message,
                            items = if (replace) emptyList() else s.items,
                        )
                    },
                )
            }
        }
    }
}
