/*
 * Copyright 2026 Nika contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package com.google.android.accessibility.talkback.macros

import android.content.Context
import com.google.android.accessibility.utils.NikaDiag
import java.io.File

/**
 * Nika SmartKey (version 101): the dictionary of the keyboard T9. One press for each letter; the words of the key
 * presses are found in the dictionary (the assets nika_t9_uk.dic and nika_t9_en.dic: the words sorted by their keys,
 * each with its place in the list of the most used words). The words that follow a word come from nika_t9_uk_next.txt
 * and from what the person types. The words typed letter by letter and the chosen words are remembered on the phone
 * (not in password fields), so they come first next time.
 *
 * Word lists: FrequencyWords by Hermit Dave (CC BY-SA 4.0, from OpenSubtitles) and the corpus BrUK (brown-uk).
 */
object NikaT9Dict {
  const val UK = 0
  const val EN = 1

  private val UK_KEYS = listOf("абвгґ", "дежєз", "иіїйк", "лмно", "прст", "уфхц", "чшщю", "яь")
  private val EN_KEYS = listOf("abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz")
  private const val MAX_LEARNED = 4000
  private const val MAX_NEXT = 3000

  private class Lang(val words: Array<String>, val rank: IntArray, val next: HashMap<String, Array<String>>)

  private val langs = arrayOfNulls<Lang>(2)
  private val maps = arrayOf(keyMap(UK_KEYS), keyMap(EN_KEYS))
  private val learned = arrayOf(HashMap<String, Int>(), HashMap<String, Int>())
  private val learnedNext = arrayOf(HashMap<String, HashMap<String, Int>>(), HashMap<String, HashMap<String, Int>>())
  private var learnedLoaded = false
  private var dirty = false
  private val lock = Any()

  private fun keyMap(keys: List<String>): HashMap<Char, Char> {
    val m = HashMap<Char, Char>()
    for ((i, g) in keys.withIndex()) for (ch in g) m[ch] = ('2' + i)
    return m
  }

  /** The keys of [word] ("привіт" is "665448"), or null if a letter is not of [lang]. The apostrophe has no key. */
  fun code(word: String, lang: Int): String? {
    val m = maps[lang]
    val sb = StringBuilder(word.length)
    for (ch0 in word) {
      val ch = ch0.lowercaseChar()
      if (ch == '\'' || ch == '’' || ch == 'ʼ') continue
      sb.append(m[ch] ?: return null)
    }
    return if (sb.isEmpty()) null else sb.toString()
  }

  /** Loads the dictionaries in the background, so that the first key does not wait. */
  fun preload(context: Context) {
    val c = context.applicationContext ?: context
    Thread {
        try {
          get(c, UK)
          get(c, EN)
        } catch (e: Throwable) {
          // the first key loads them
        }
      }
      .start()
  }

  private fun get(c: Context, lang: Int): Lang? {
    synchronized(lock) {
      loadLearned(c)
      langs[lang]?.let { return it }
      val t0 = System.currentTimeMillis()
      val name = if (lang == UK) "nika_t9_uk" else "nika_t9_en"
      val words = ArrayList<String>(46000)
      val ranks = ArrayList<Int>(46000)
      try {
        c.assets.open("$name.dic").bufferedReader(Charsets.UTF_8).useLines { seq ->
          for (line in seq) {
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            words.add(line.substring(0, tab))
            ranks.add(line.substring(tab + 1).toIntOrNull() ?: 99999)
          }
        }
      } catch (e: Exception) {
        NikaDiag.log("t9", "the dictionary $name is not loaded: $e")
        return null
      }
      val next = HashMap<String, Array<String>>()
      if (lang == UK) {
        try {
          c.assets.open("nika_t9_uk_next.txt").bufferedReader(Charsets.UTF_8).useLines { seq ->
            for (line in seq) {
              val tab = line.indexOf('\t')
              if (tab <= 0) continue
              next[line.substring(0, tab)] = line.substring(tab + 1).split(' ').filter { it.isNotEmpty() }.toTypedArray()
            }
          }
        } catch (e: Exception) {
          // no next words, only the learned ones
        }
      }
      val l = Lang(words.toTypedArray(), ranks.toIntArray(), next)
      langs[lang] = l
      NikaDiag.log("t9", "the dictionary $name: " + words.size + " words, loaded in " + (System.currentTimeMillis() - t0) + " ms")
      return l
    }
  }

  /** The first index of the words whose keys start with [seq] (the words are sorted by their keys). */
  private fun lowerBound(l: Lang, lang: Int, seq: String): Int {
    var lo = 0
    var hi = l.words.size
    while (lo < hi) {
      val mid = (lo + hi) ushr 1
      val c = code(l.words[mid], lang) ?: ""
      if (c < seq) lo = mid + 1 else hi = mid
    }
    return lo
  }

  private fun score(rank: Int, used: Int, nextPlace: Int): Double {
    var s = 1000.0 / (rank + 20)
    if (used > 0) s += 30.0 + used * 8.0
    if (nextPlace >= 0) s += 60.0 / (nextPlace + 1)
    return s
  }

  /** The letters of [word] for the first [n] keys (the apostrophe inside is kept). */
  private fun stem(word: String, n: Int): String {
    var k = 0
    val sb = StringBuilder()
    for (ch in word) {
      if (k >= n) break
      sb.append(ch)
      if (ch != '\'' && ch != '’' && ch != 'ʼ') k++
    }
    return sb.toString()
  }

  /**
   * The words for the keys [seq]: first the whole words with exactly these keys (the most used, the learned and the
   * ones that often follow [prev] first), then the beginnings of longer words.
   */
  fun candidates(context: Context, lang: Int, seq: String, prev: String?): List<String> {
    if (seq.isEmpty()) return emptyList()
    val l = get(context, lang)
    val exact = HashMap<String, Double>()
    val longer = HashMap<String, Double>()
    val used = learned[lang]
    val nextList = nextOf(lang, prev, l)
    fun add(w: String, rank: Int) {
      val c = code(w, lang) ?: return
      if (!c.startsWith(seq)) return
      val s = score(rank, used[w] ?: 0, nextList.indexOf(w))
      if (c.length == seq.length) {
        if (s > (exact[w] ?: -1.0)) exact[w] = s
      } else {
        val st = stem(w, seq.length)
        if (s > (longer[st] ?: -1.0)) longer[st] = s
      }
    }
    if (l != null) {
      var i = lowerBound(l, lang, seq)
      var n = 0
      while (i < l.words.size && n < 6000) {
        val w = l.words[i]
        val c = code(w, lang) ?: ""
        if (!c.startsWith(seq)) break
        add(w, l.rank[i])
        i++
        n++
      }
    }
    for (w in used.keys) add(w, 50000)
    val out = ArrayList<String>()
    exact.entries.sortedByDescending { it.value }.take(12).forEach { out.add(it.key) }
    longer.entries.sortedByDescending { it.value }.forEach {
      if (out.size < 16 && !out.contains(it.key)) out.add(it.key)
    }
    return out
  }

  private fun nextOf(lang: Int, prev: String?, l: Lang?): List<String> {
    if (prev.isNullOrEmpty()) return emptyList()
    val p = prev.lowercase()
    val out = ArrayList<String>()
    learnedNext[lang][p]?.entries?.sortedByDescending { it.value }?.forEach { out.add(it.key) }
    l?.next?.get(p)?.forEach { if (!out.contains(it)) out.add(it) }
    return out
  }

  /** The words that may come after [prev]: the learned ones first, then the ones of the dictionary. */
  fun nextWords(context: Context, lang: Int, prev: String?): List<String> {
    val l = get(context, lang)
    return nextOf(lang, prev, l).take(10)
  }

  /** Remembers that [word] was typed (after [prev]). */
  fun learn(context: Context, lang: Int, word: String, prev: String?) {
    val w = word.lowercase()
    if (w.length < 2 || code(w, lang) == null) return
    synchronized(lock) {
      loadLearned(context)
      val m = learned[lang]
      m[w] = (m[w] ?: 0) + 1
      if (m.size > MAX_LEARNED) trim(m)
      if (!prev.isNullOrEmpty() && code(prev, lang) != null) {
        val p = prev.lowercase()
        val nm = learnedNext[lang].getOrPut(p) { HashMap() }
        nm[w] = (nm[w] ?: 0) + 1
        if (learnedNext[lang].size > MAX_NEXT) learnedNext[lang].remove(learnedNext[lang].keys.first())
      }
      dirty = true
    }
  }

  private fun trim(m: HashMap<String, Int>) {
    val keep = m.entries.sortedByDescending { it.value }.take(MAX_LEARNED * 3 / 4).map { it.key to it.value }
    m.clear()
    for ((k, v) in keep) m[k] = v
  }

  private fun file(c: Context): File? =
    try {
      File(c.filesDir, "nika_t9_learned.txt")
    } catch (e: Throwable) {
      null
    }

  private fun loadLearned(c: Context) {
    if (learnedLoaded) return
    learnedLoaded = true
    try {
      val f = file(c) ?: return
      if (!f.exists()) return
      f.forEachLine(Charsets.UTF_8) { line ->
        val p = line.split('\t')
        val lang = if (p.size > 1 && p[1] == "en") EN else UK
        if (p.size == 4 && p[0] == "W") learned[lang][p[2]] = p[3].toIntOrNull() ?: 1
        if (p.size == 5 && p[0] == "N") learnedNext[lang].getOrPut(p[2]) { HashMap() }[p[3]] = p[4].toIntOrNull() ?: 1
      }
    } catch (e: Throwable) {
      // before the first unlock the file cannot be read: nothing is learned yet
      learnedLoaded = false
    }
  }

  /** Writes the learned words to the phone (when the field is left). */
  fun save(context: Context) {
    val text: String
    synchronized(lock) {
      if (!dirty) return
      val sb = StringBuilder()
      for (lang in 0..1) {
        val ln = if (lang == EN) "en" else "uk"
        for ((w, n) in learned[lang]) sb.append("W\t").append(ln).append('\t').append(w).append('\t').append(n).append('\n')
        for ((p, m) in learnedNext[lang]) for ((w, n) in m) {
          sb.append("N\t").append(ln).append('\t').append(p).append('\t').append(w).append('\t').append(n).append('\n')
        }
      }
      text = sb.toString()
      dirty = false
    }
    try {
      file(context)?.writeText(text, Charsets.UTF_8)
    } catch (e: Throwable) {
      NikaDiag.log("t9", "the learned words are not saved: $e")
    }
  }
}
