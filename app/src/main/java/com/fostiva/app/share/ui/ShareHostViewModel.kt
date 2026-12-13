package com.fostiva.app.share.ui

import androidx.lifecycle.ViewModel
import com.fostiva.app.share.service.ShareSessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** Donne à ShareHost (Compose) l'accès au gestionnaire de session singleton. */
@HiltViewModel
class ShareHostViewModel @Inject constructor(val manager: ShareSessionManager) : ViewModel()