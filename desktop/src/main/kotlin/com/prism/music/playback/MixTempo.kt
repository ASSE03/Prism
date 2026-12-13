package com.prism.music.playback

/**
 * desktop/picture (B28): the one part of the phone's MixTempo the shared VideoSync calls. On a phone a scan steps aside
 * while the sound runs dry; the desktop's analysis runs on its own background threads, so there is nothing to wait for.
 */
class MixTempo private constructor() {
    companion object {
        fun ease() {}
    }
}
