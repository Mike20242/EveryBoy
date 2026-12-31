package com.everyboy.app

object EveryBoyIntroNative {
    init {
        System.loadLibrary("everyboy_intro")
    }

    external fun getWidth(): Int
    external fun getHeight(): Int
    external fun getTotalFrames(): Int
    external fun getAudioSampleCount(): Int
    external fun renderFrame(frameIdx: Int, outPixels: IntArray)
    external fun generateAudio(outSamples: ShortArray)
}
