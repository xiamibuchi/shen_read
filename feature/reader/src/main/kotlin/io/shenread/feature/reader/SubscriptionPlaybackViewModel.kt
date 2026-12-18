package io.shenread.feature.reader

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.data.source.ContentArticleResources
import javax.inject.Inject

@HiltViewModel
class SubscriptionPlaybackViewModel @Inject constructor(val resources: ContentArticleResources) : ViewModel()
