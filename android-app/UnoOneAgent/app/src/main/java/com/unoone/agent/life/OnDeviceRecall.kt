// UnoOne Mobile public edition. Local fallback when no optional vector table is packaged. See root NOTICE.md.
package com.unoone.agent.life

import java.io.DataInputStream
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.sqrt

/** Compact, mean pooled, row-scaled int8 static vectors. No JNI/model lease, no text on disk.
 * English WordPiece subset: punctuation and unknown words aren't treated as evidence. */
internal class PocketVectors private constructor(
    private val tokens: Map<String,Int>, private val values: ByteArray, private val scales: FloatArray
) {
    fun embed(text: String): FloatArray? {
        val out = FloatArray(64); var count=0
        for (m in WORD.findAll(text.take(512).lowercase(Locale.ROOT)).take(64)) {
            val word=m.value
            if (word in FILLER || word.length !in 2..48) continue
            var at=0; val ids=IntArray(8); var used=0
            while (at < word.length && used<ids.size) {
                var end=word.length
                while (end>at) {
                    val id=tokens[(if (at==0) "" else "##")+word.substring(at,end)]
                    if (id!=null) { ids[used++]=id; break }
                    end--
                }
                if (end==at) break
                at=end
            }
            if (at!=word.length || used>4) continue
            for (j in 0 until used) {
                val id=ids[j]; val k=scales[id]/used
                for (i in out.indices) out[i]+=values[id*64+i]*k
            }
            count++
        }
        if (count==0) return null
        val norm=sqrt(dot(out,out)); if (norm<=0f || !norm.isFinite()) return null
        for (i in out.indices) out[i]/=norm
        return out
    }
    companion object {
        private val WORD=Regex("[a-z]+")
        private val FILLER="the a an is am was are were be of i we he she it me my our this that you about did tell said what which where how when why can remember have has had do does for with to and or in at on from by".split(' ').toSet()
        fun dot(a:FloatArray,b:FloatArray):Float { var n=0f; for (i in a.indices) n+=a[i]*b[i];return n }
        fun load():PocketVectors {
            val data=checkNotNull(PocketVectors::class.java.getResourceAsStream("/unoone/potion2.q8")).use { it.readBytes() }
            val sha=MessageDigest.getInstance("SHA-256").digest(data).joinToString(""){"%02x".format(it)}
            check(sha=="a6efe0c636ef3d7f64fe2aaae39e216c05a37547be2c561659efe5bcb6d0978d")
            val d=DataInputStream(data.inputStream());check(d.readInt()==0x554d5631 && d.readInt()==29528 && d.readInt()==64)
            val vec=ByteArray(29528*64);val scale=FloatArray(29528);val ids=HashMap<String,Int>(40000)
            for (i in scale.indices) {
                val utf=ByteArray(d.readUnsignedShort());d.readFully(utf);ids[String(utf,Charsets.UTF_8)]=i
                scale[i]=d.readFloat(); d.readFully(vec,i*64,64)
            }
            check(d.read()==-1);return PocketVectors(ids,vec,scale)
        }
    }
}

/** Retrieve candidates only. Never feeds a tool, permission, replacement or deletion decision.
 * Rebuild from active encrypted-store rows, not prior hits. Cache holds hashes and vectors only. */
internal object OnDeviceRecall {
    private val model by lazy { try { PocketVectors.load() } catch (_: Exception) { null } }
    private val cache=object:LinkedHashMap<String,FloatArray>(256,0.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?)=size>2048
    }
    @Synchronized fun clear() = cache.clear()
    private val english=Regex("^[a-zA-Z ,.'’?-]+$")
    private val sensitive=Regex("""(?i)\b(?:password|account|credit|otp|pin|medical|disease|medicine|medication|prescription|balance|address|phone|bank|passport|salary|diagnosis|pay|transfer|send|delete|forget|remember|not|never|no|except|without)\b""")
    data class Match(val text:String,val score:Float)

    // Require every content word and at least two distinct terms. Unknown
    // words are retained so an unsupported qualifier cannot broaden a match.
    private val variants = listOf(
        "car cars automobile automobiles", "repair repairs maintenance servicing",
        "bicycle bicycles bike bikes", "trip trips journey journeys",
        "train trains railway rail", "ticket tickets", "booking bookings reservation reservations",
        "flight flights", "movie movies film films", "book books", "colour color colours colors",
        "supper dinner", "shop shops store stores",
        "gift gifts present presents", "birthday birthdays", "holiday vacation",
        "favourite favorite", "meeting meetings appointment appointments"
    ).flatMap { group ->
        val words = group.split(' ')
        words.map { it to words.first() }
    }.toMap()
    private val token = Regex("[a-z]+")
    private val filler = setOf("a", "an", "the", "i", "my", "is", "are", "at", "of", "for", "to")
    private fun terms(text: String): Set<String> =
        token.findAll(text.lowercase(Locale.ROOT)).map { it.value }.filterNot { it in filler }
            .map { variants[it] ?: it }.toSet()

    private fun lexicalMatches(query: String, facts: List<LivingMemory.Fact>): List<Match> {
        val wanted = terms(query)
        if (wanted.size < 2 || wanted.none { it in variants }) return emptyList()
        return facts.asSequence().filter { it.status == LivingMemory.Status.ACTIVE }
            .take(LivingMemory.MAX_FACTS)
            .filter { fact ->
                val t = fact.text
                t.length in 3..300 && english.matches(t) && !sensitive.containsMatchIn(t) &&
                    !LivingMemory.isSecret(t) && terms(t).containsAll(wanted)
            }
            .sortedByDescending { it.toldAt }.distinctBy { it.text }.take(3)
            .map { Match(it.text, 1f) }.toList()
    }
    @Synchronized fun related(query:String, facts:List<LivingMemory.Fact>):List<Match> {
        if (facts.isEmpty() || query.length !in 3..160 || !english.matches(query) || sensitive.containsMatchIn(query) || LivingMemory.isSecret(query)) return emptyList()
        val m = model ?: return lexicalMatches(query, facts)
        val q=m.embed(query) ?: return emptyList()
        val sha=MessageDigest.getInstance("SHA-256")
        val top=ArrayList<Match>(4)
        for (fact in facts.asSequence().filter { it.status==LivingMemory.Status.ACTIVE }.take(LivingMemory.MAX_FACTS)) {
            val t=fact.text
            if (t.length !in 3..300 || !english.matches(t) || sensitive.containsMatchIn(t) || LivingMemory.isSecret(t)) continue
            val key=String(sha.digest(t.toByteArray()),Charsets.ISO_8859_1)
            val v=cache[key] ?: m.embed(t)?.also { cache[key]=it } ?: continue
            val score=PocketVectors.dot(q,v)
            if (score>=0.48f && top.none { it.text==t }) {
                top.add(Match(t,score));top.sortByDescending { it.score };if (top.size>3) top.removeAt(3)
            }
        }
        return top
    }
}
