package com.babysteps.nurserysensor.nursery

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns down steady background sound (a white-noise machine, a fan's hum) in one
 * channel of 16-bit audio, by spectral subtraction: it learns the noise floor in
 * each frequency band and attenuates what sits near it, by at most [FLOOR] (about
 * -20 dB), so the room still sounds like a room. A cry, a cough or fussing stands
 * well above that floor and passes through. Something that never changes is
 * learned as noise within a minute or so: this hears what's different, which is
 * what a monitor is listening for.
 *
 * Frames of [N] samples with half overlap and square-root Hann windows on both
 * sides (which overlap-add back to the input exactly), so it adds [N] samples of
 * delay: 32 ms at the camera's 16 kHz.
 */
class Denoiser {
    private val window=FloatArray(N) { sqrt(0.5-0.5*cos(2*PI*it/N)).toFloat() }
    private val cosT=DoubleArray(N/2) { cos(-2*PI*it/N) }
    private val sinT=DoubleArray(N/2) { sin(-2*PI*it/N) }
    private val input=FloatArray(N)
    private var filled=0
    private val re=DoubleArray(N)
    private val im=DoubleArray(N)
    private val noise=DoubleArray(BINS)
    private val smoothed=DoubleArray(BINS)
    private var learned=false
    private val overlap=FloatArray(N)

    /** Adds one sample; true when a hop of output is ready ([ready] 0 until [HOP]). Over time as many come out as go in. */
    fun push(s: Short): Boolean {
        input[filled++]=s.toFloat()
        if(filled<N) return false
        System.arraycopy(overlap,HOP,overlap,0,HOP); overlap.fill(0f,HOP,N)
        frame()
        System.arraycopy(input,HOP,input,0,HOP); filled=HOP
        return true
    }

    /** The k-th finished sample of the hop [push] just made ready. */
    fun ready(k: Int): Short=done[k].toInt().coerceIn(-32768,32767).toShort()

    private val done=FloatArray(HOP)

    fun reset() {
        input.fill(0f); overlap.fill(0f); filled=0
        noise.fill(0.0); smoothed.fill(0.0); learned=false
    }

    private fun frame() {
        for(i in 0 until N) { re[i]=(input[i]*window[i]).toDouble(); im[i]=0.0 }
        fft(re,im,inverse=false)
        for(b in 0 until BINS) {
            val power=re[b]*re[b]+im[b]*im[b]
            smoothed[b]=if(learned) 0.5*smoothed[b]+0.5*power else power
            // The floor is the band's average while it sounds like the floor; something well above it
            // (a cry) only nudges it up slowly, so a level change in the room is still learned.
            noise[b]=when {
                !learned -> power
                power<NEAR*noise[b] -> 0.95*noise[b]+0.05*power
                else -> noise[b]*RISE
            }
            val gain=if(smoothed[b]<=0.0) FLOOR else max(FLOOR,sqrt(max(0.0,1.0-OVER*noise[b]/smoothed[b])))
            re[b]*=gain; im[b]*=gain
            if(b in 1 until N/2) { re[N-b]=re[b]; im[N-b]=-im[b] }
        }
        learned=true
        fft(re,im,inverse=true)
        for(i in 0 until N) overlap[i]+=(re[i]/N).toFloat()*window[i]
        // The first half now holds this frame plus the previous one's tail: finished.
        System.arraycopy(overlap,0,done,0,HOP)
    }

    /** In-place radix-2 FFT (unscaled). */
    private fun fft(re: DoubleArray,im: DoubleArray,inverse: Boolean) {
        var j=0
        for(i in 1 until N) {
            var bit=N shr 1
            while(j and bit!=0) { j=j xor bit; bit=bit shr 1 }
            j=j xor bit
            if(i<j) { var t=re[i]; re[i]=re[j]; re[j]=t; t=im[i]; im[i]=im[j]; im[j]=t }
        }
        var len=2
        while(len<=N) {
            val step=N/len
            for(start in 0 until N step len) for(k in 0 until len/2) {
                val c=cosT[k*step]; val s=if(inverse) -sinT[k*step] else sinT[k*step]
                val a=start+k; val b=a+len/2
                val tr=re[b]*c-im[b]*s; val ti=re[b]*s+im[b]*c
                re[b]=re[a]-tr; im[b]=im[a]-ti; re[a]+=tr; im[a]+=ti
            }
            len=len shl 1
        }
    }

    companion object {
        const val N=512
        const val HOP=N/2
        private const val BINS=N/2+1
        /** Most it turns a band down (0.1 = -20 dB). */
        const val FLOOR=0.1
        /** Over-subtraction: takes off a little more than the floor, which keeps the hiss from bubbling. */
        private const val OVER=3.0
        /** Within this many times the floor's power, a frame counts as more of the floor. */
        private const val NEAR=4.0
        /** How fast the learned floor may rise per frame (~3 dB in 20 s at 16 kHz). */
        private val RISE=min(1.01,Math.pow(2.0,1.0/1250))
    }
}
