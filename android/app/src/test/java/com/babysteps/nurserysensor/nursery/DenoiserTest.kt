package com.babysteps.nurserysensor.nursery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class DenoiserTest {
    private val rate=16_000

    /** Runs [input] through; output sample i is input sample i (it arrives [Denoiser.N] samples later, the tail never). */
    private fun run(input: ShortArray): ShortArray {
        val d=Denoiser()
        val out=ArrayList<Short>(input.size)
        for(s in input) if(d.push(s)) for(k in 0 until Denoiser.HOP) out+=d.ready(k)
        return ShortArray(input.size) { i -> out.getOrElse(i) { 0 } }
    }

    private fun rms(a: ShortArray,from: Int,to: Int)=sqrt((from until to).sumOf { a[it].toDouble()*a[it] }/(to-from))
    private fun db(x: Double)=20*log10(x)

    private fun whiteNoise(n: Int,level: Double,seed: Int=1): DoubleArray {
        val r=Random(seed)
        return DoubleArray(n) { (r.nextDouble()*2-1)*level }
    }

    @Test fun turnsDownSteadyWhiteNoise() {
        val noise=whiteNoise(rate*10,3000.0)
        val out=run(ShortArray(noise.size) { noise[it].toInt().toShort() })
        val input=ShortArray(noise.size) { noise[it].toInt().toShort() }
        // After a couple of seconds learning the room.
        val drop=db(rms(input,rate*3,rate*10))-db(rms(out,rate*3,rate*10))
        assertTrue("white noise down only ${"%.1f".format(drop)} dB",drop>=12)
    }

    @Test fun letsACryThroughTheNoise() {
        val n=rate*8
        val noise=whiteNoise(n,2000.0)
        // A 450 Hz wail with harmonics, 6 to 7 s in, well above the hiss.
        val cry=DoubleArray(n) { i ->
            if(i in rate*6 until rate*7) (1..4).sumOf { h -> 4000.0/h*sin(2*PI*450*h*i/rate) } else 0.0
        }
        val withCry=ShortArray(n) { (noise[it]+cry[it]).toInt().coerceIn(-32768,32767).toShort() }
        val cryOnly=ShortArray(n) { cry[it].toInt().toShort() }
        val out=run(withCry)
        val from=rate*6+rate/10; val to=rate*7-rate/10
        val kept=db(rms(out,from,to))-db(rms(cryOnly,from,to))
        assertTrue("cry level changed by ${"%.1f".format(kept)} dB",kept>-3)
        // And the hiss around it is still turned down.
        assertTrue(db(rms(withCry,rate*4,rate*6))-db(rms(out,rate*4,rate*6))>=10)
    }

    @Test fun reconstructsSoundWithNothingToRemove() {
        // A gentle chirp that never sits still: no band holds steady long enough to be learned as noise.
        val n=rate*2
        val input=ShortArray(n) { i -> val t=i.toDouble()/rate; (8000*sin(2*PI*(200*t+1500*t*t))).toInt().toShort() }
        val out=run(input)
        val err=sqrt((rate/2 until n-Denoiser.N).sumOf { val e=(out[it]-input[it]).toDouble(); e*e }/(n-Denoiser.N-rate/2))
        assertTrue("error ${"%.0f".format(err)} vs ${"%.0f".format(rms(input,rate/2,n))}",db(rms(input,rate/2,n))-db(err)>20)
    }

    @Test fun emitsAsManySamplesAsItTakes() {
        val d=Denoiser()
        var emitted=0
        repeat(Denoiser.HOP*100) { if(d.push(0)) emitted+=Denoiser.HOP }
        assertEquals(Denoiser.HOP*99,emitted)
    }
}
