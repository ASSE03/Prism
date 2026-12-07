package com.prism.music.data.canvas

/**
 * Desktop stand-in for the phone's CanvasArtwork (a song's animated cover or video loop). Canvas isn't on the desktop
 * yet (milestone 5): nothing makes one, so the lyrics' "Canvas" background shows the blurred cover, as the phone does
 * for a song without one.
 */
data class CanvasArtwork(val url: String)
