package com.inkhtml.app

import android.app.Application
import android.webkit.WebView
import com.inkhtml.app.data.LibraryRepository
import com.inkhtml.app.data.NoteRepository
import com.inkhtml.app.data.PreferencesStore
import com.inkhtml.app.server.LocalHtmlServer

class InkHtmlApplication : Application() {

    lateinit var preferencesStore: PreferencesStore
        private set
    lateinit var noteRepository: NoteRepository
        private set
    lateinit var libraryRepository: LibraryRepository
        private set
    lateinit var localHtmlServer: LocalHtmlServer
        private set

    override fun onCreate() {
        super.onCreate()
        WebView.enableSlowWholeDocumentDraw()

        preferencesStore = PreferencesStore(this)
        noteRepository = NoteRepository(this)
        libraryRepository = LibraryRepository(this, noteRepository, preferencesStore)
        localHtmlServer = LocalHtmlServer(libraryRepository.libraryRootDir)
        localHtmlServer.start()
    }
}
