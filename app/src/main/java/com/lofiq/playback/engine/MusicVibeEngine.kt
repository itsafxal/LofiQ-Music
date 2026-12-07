package com.lofiq.playback.engine

import com.lofiq.core.model.Song
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.MusicContentClassifier

enum class MusicLanguage(val displayName: String, val searchKeyword: String) {
    MALAYALAM("Malayalam", "Malayalam"),
    TAMIL("Tamil", "Tamil"),
    HINDI("Hindi", "Hindi Bollywood"),
    TELUGU("Telugu", "Telugu"),
    PUNJABI("Punjabi", "Punjabi"),
    KANNADA("Kannada", "Kannada"),
    ENGLISH("English", "English"),
    OTHER("All-Rounder", "")
}

enum class MusicMood(val displayName: String, val searchTags: List<String>, val emoji: String) {
    ROMANTIC("Romantic & Love", listOf("Romantic", "Love Hits", "Melodies", "Kadhal Songs", "Pranayam"), "❤️"),
    TRIP_VIBES("Trip & Drive Vibes", listOf("Trip Songs", "Night Drive", "Travel Vibe", "Bass Beats", "Party Dance"), "🚗"),
    BREAKUP_SAD("Sad & Heartbreak", listOf("Sad Songs", "Breakup Hits", "Emotional Melodies", "Heartbreak"), "💔"),
    CHILL_LOFI("Chill & Acoustic", listOf("Chill Acoustic", "Lo-Fi Beats", "Unplugged", "Calm Relax", "Midnight Vibe"), "☕"),
    RAP_HIPHOP("Rap & Hip-Hop", listOf("Rap Hits", "Hip-Hop Beats", "Drill Trap", "Street Beats"), "🔥"),
    DEVOTIONAL("Devotional & Spiritual", listOf("Devotional Hits", "Spiritual", "Bhajan", "Keerthanam"), "🙏"),
    ALL_ROUNDER("Vibe Hits", listOf("Top Hits", "Popular Songs", "Best Tracks"), "✨")
}

data class VibeClassification(
    val language: MusicLanguage,
    val mood: MusicMood
) {
    val displayTag: String
        get() = "${mood.emoji} ${language.displayName} ${mood.displayName}"
}

@Deprecated(
    message = "Legacy classifier retained only for MusicMood test compatibility; automatic queue runtime paths must use QueueRecommendationEngine and QueueAdmissionGate."
)
object MusicVibeEngine {

    private val malayalamKeywords = listOf(
        "malayalam", "mollywood", "kerala", "muzik247", "saregama malayalam", "goodwill entertainments",
        "manorama music", "satyam audios", "millennium audios", "123musix", "think music malayalam",
        "sushin shyam", "shaan rahman", "hesham abdul wahab", "vidyasagar", "deepak dev",
        "gopi sundar", "gopisundar", "vineeth sreenivasan", "k.j. yesudas", "yesudas", "k.s. chithra",
        "job kurian", "rex vijayan", "sithara krishnakumar", "vijay yesudas", "bijibal", "m jayachandran",
        "aavesham", "manjummel", "varshangalkku", "premalu", "minnal", "hridayam", "kumbalangi",
        "premam", "dabzee", "baby jean", "fejo", "neeraj madhav", "vishnu vijay", "christo xavier",
        "jakes bejoy", "bougainvillea", "aaradhike", "darshana", "illuminati", "jaada", "scene mone",
        "bramayugam", "neru", "thalavara", "khalifa", "katha", "swapnam", "sneham", "pranayam",
        "kaathal", "mazha", "puzha", "kannil", "neeyum", "njanum", "raave", "venal",
        "m.g. sreekumar", "mg sreekumar", "unni menon", "madhu balakrishnan", "najim arshad", "shweta mohan"
    )

    private val malayalamShortTokens = setOf("oru", "njan", "ente", "arm", "dq", "mhr")

    private val tamilKeywords = listOf(
        "tamil", "kollywood", "sai abhyankkar", "sai abhyankar", "aasa kooda", "katchi sera",
        "anirudh", "ar rahman", "a.r. rahman", "yuvan shankar", "harris jayaraj", "sid sriram",
        "imman", "santhosh narayanan", "ilaiyaraaja", "ilayaraja", "balasubrahmanyam", "pradeep kumar",
        "sean roldan", "gv prakash", "g.v. prakash", "vijay antony", "hiphop tamizha", "siddhu kumar",
        "stephen zechariah", "paal dabba", "leon james", "dhibu ninan", "ghibran",
        "thalapathy", "sivakarthikeyan", "jailer", "kaadhal", "kadhal", "anbe", "unnaale",
        "kanave", "vizhi", "pirivu", "kuthu", "arabic kuthu", "hukum", "naa ready",
        "vikram vedha", "amaran", "viduthalai", "alaipayuthey", "munbe vaa"
    )

    private val tamilShortTokens = setOf("spb", "sk", "leo", "vikram")

    private val hindiKeywords = listOf(
        "hindi", "bollywood", "t-series", "tseries", "zee music", "sony music india",
        "tips official", "speed records", "white hill", "desi music factory",
        "arijit singh", "arijit", "shreya ghoshal", "pritam", "vishal-shekhar", "sachin-jigar", "atif aslam",
        "mohit chauhan", "jubin nautiyal", "badshah", "neha kakkar", "amit trivedi",
        "alka yagnik", "kumar sanu", "sonu nigam", "darshan raval", "armaan malik", "mithoon",
        "honey singh", "tanishk bagchi", "b praak", "jasleen royal", "anuv jain",
        "prateek kuhad", "stebin ben", "vishal mishra", "seedhe maut",
        "mc stan", "raftaar", "kesariya", "tum hi ho", "channa mereya", "mohabbat",
        "pyaar", "zindagi", "raataan lambiyan", "apna bana le", "chaleya", "o maahi", "ve kamleya",
        "aashiqui", "rockstar", "tamasha", "brahmastra", "jawan", "pathaan"
    )

    private val hindiShortTokens = setOf("yrf", "kk", "dil", "sanam", "tere", "meri", "hum", "tum")

    private val teluguKeywords = listOf(
        "telugu", "tollywood", "aditya music", "lahari music", "devi sri prasad", "thaman",
        "anup rubens", "keeravaani", "keeravani", "anurag kulkarni", "ram miriyala", "ramajogayya",
        "pushpa", "devara", "kalki", "salaar", "samajavaragamana", "butta bomma", "oo antava",
        "srivalli", "manasu", "cheliya", "sita ramam", "ala vaikunthapurramuloo"
    )

    private val teluguShortTokens = setOf("dsp", "rrr", "prema", "naa")

    private val punjabiKeywords = listOf(
        "punjabi", "pollywood", "diljit dosanjh", "ap dhillon", "karan aujla", "sidhu moose wala",
        "moosewala", "shubh", "gurdas maan", "jassie gill", "harrdy sandhu", "ammy virk",
        "maninder buttar", "guru randhawa", "mankirt aulakh", "born to shine", "proper patola"
    )

    private val englishKeywords = listOf(
        "ed sheeran", "taylor swift", "the weeknd", "justin bieber", "billie eilish",
        "post malone", "bruno mars", "dua lipa", "coldplay", "imagine dragons",
        "ariana grande", "maroon 5", "charlie puth", "shawn mendes", "olivia rodrigo",
        "chainsmokers", "marshmello", "alan walker", "david guetta", "calvin harris", "english",
        "billboard", "synthwave"
    )

    private val romanticKeywords = listOf(
        "romantic", "romance", "love song", "melody", "melodies", "kadhal", "kaadhal", "pranayam", "premam",
        "ishq", "mohabbat", "duet", "heart", "soulmate", "vizhi", "kannil", "sneham", "unakkaga", "kanave",
        "malare", "aaradhike", "darshana", "uyire", "thalli pogathey", "tum hi ho", "kesariya", "enodu nee",
        "kannazhaga", "anbe", "valentines", "propose", "pyaar", "saibo", "humsafar", "zaalima", "samajavaragamana"
    )

    private val tripKeywords = listOf(
        "trip", "travel", "night drive", "road trip", "highway", "party", "dance", "beat", "bass boosted",
        "phonk", "edm", "club", "kuthu", "aavesham", "illuminati", "jaada", "workout", "dj remix", "banger",
        "mass", "arabic kuthu", "badass", "naa ready", "tauba tauba"
    )

    private val sadKeywords = listOf(
        "breakup", "break up", "sad", "tears", "heartbreak", "heart broken",
        "lonely", "dard", "pirivu", "vali", "sogam", "maranam", "kanneer",
        "thaniye", "channa mereya", "judai", "tadap", "emotional", "goodbye", "tanhaai", "roothna"
    )

    private val chillKeywords = listOf(
        "chill", "lofi", "lo-fi", "acoustic", "unplugged", "calm", "relax", "relaxing", "peaceful",
        "coffee", "breeze", "soothing", "midnight", "soft melody", "serene"
    )

    private val rapKeywords = listOf(
        "hip hop", "hiphop", "hip-hop", "drill", "trap", "cypher", "freestyle", "rapper",
        "fejo", "vedan", "neeraj madhav", "dabzee", "baby jean", "thirumali", "m.h.r",
        "hanumankind", "asal kolaar", "arivu", "paal dabba", "divine", "emiway", "mc stan",
        "seedhe maut", "krsna", "kr\$na", "raftaar", "ikka", "kendrick lamar", "travis scott"
    )

    private val devotionalKeywords = listOf(
        "devotional", "bhajan", "keerthanam", "stotram", "aarti", "qawwali", "naath", "prayer",
        "harivarasanam", "ayyappa", "chant", "hanuman chalisa", "shiva tandav", "suprabhatam", "spiritual"
    )

    fun classify(song: Song): VibeClassification {
        val lang = detectLanguage(song.title, song.artist, song.album, song.language)
        val mood = detectMood(song.title, song.artist, song.album)
        return VibeClassification(lang, mood)
    }

    fun detectLanguage(
        title: String,
        artist: String,
        album: String = "",
        explicitLanguage: String = ""
    ): MusicLanguage {
        if (explicitLanguage.isNotBlank()) {
            when (explicitLanguage.trim().lowercase()) {
                "malayalam" -> return MusicLanguage.MALAYALAM
                "tamil" -> return MusicLanguage.TAMIL
                "hindi" -> return MusicLanguage.HINDI
                "telugu" -> return MusicLanguage.TELUGU
                "punjabi" -> return MusicLanguage.PUNJABI
                "kannada" -> return MusicLanguage.KANNADA
                "english" -> return MusicLanguage.ENGLISH
            }
        }

        val trackText = "$title $album"
        val fullText = "$title $artist $album"
        val trackLower = trackText.lowercase()
        val fullLower = fullText.lowercase()
        val trackTokens = tokenizeWords(trackLower)
        val fullTokens = tokenizeWords(fullLower)

        if (fullText.any { it in '\u0D00'..'\u0D7F' }) return MusicLanguage.MALAYALAM
        if (fullText.any { it in '\u0B80'..'\u0BFF' }) return MusicLanguage.TAMIL
        if (fullText.any { it in '\u0900'..'\u097F' }) return MusicLanguage.HINDI
        if (fullText.any { it in '\u0C00'..'\u0C7F' }) return MusicLanguage.TELUGU
        if (fullText.any { it in '\u0C80'..'\u0CFF' }) return MusicLanguage.KANNADA

        // Prefer track/album signals first so multilingual artists aren't misattributed
        if (malayalamKeywords.any { trackLower.contains(it) } || trackTokens.any { it in malayalamShortTokens }) return MusicLanguage.MALAYALAM
        if (tamilKeywords.any { trackLower.contains(it) } || trackTokens.any { it in tamilShortTokens }) return MusicLanguage.TAMIL
        if (hindiKeywords.any { trackLower.contains(it) } || trackTokens.any { it in hindiShortTokens }) return MusicLanguage.HINDI
        if (teluguKeywords.any { trackLower.contains(it) } || trackTokens.any { it in teluguShortTokens }) return MusicLanguage.TELUGU
        if (punjabiKeywords.any { trackLower.contains(it) }) return MusicLanguage.PUNJABI
        if (englishKeywords.any { trackLower.contains(it) }) return MusicLanguage.ENGLISH

        if (malayalamKeywords.any { fullLower.contains(it) } || fullTokens.any { it in malayalamShortTokens }) return MusicLanguage.MALAYALAM
        if (tamilKeywords.any { fullLower.contains(it) } || fullTokens.any { it in tamilShortTokens }) return MusicLanguage.TAMIL
        if (hindiKeywords.any { fullLower.contains(it) } || fullTokens.any { it in hindiShortTokens }) return MusicLanguage.HINDI
        if (teluguKeywords.any { fullLower.contains(it) } || fullTokens.any { it in teluguShortTokens }) return MusicLanguage.TELUGU
        if (punjabiKeywords.any { fullLower.contains(it) }) return MusicLanguage.PUNJABI
        if (englishKeywords.any { fullLower.contains(it) }) return MusicLanguage.ENGLISH

        return MusicLanguage.OTHER
    }

    fun detectMood(title: String, artist: String, album: String = ""): MusicMood {
        val text = "$title $artist $album".lowercase()
        val tokens = tokenizeWords(text)

        if (devotionalKeywords.any { text.contains(it) }) return MusicMood.DEVOTIONAL
        if (rapKeywords.any { text.contains(it) } || "rap" in tokens) return MusicMood.RAP_HIPHOP
        if (sadKeywords.any { text.contains(it) }) return MusicMood.BREAKUP_SAD
        if (tripKeywords.any { text.contains(it) } || "dance" in tokens) return MusicMood.TRIP_VIBES
        if (romanticKeywords.any { text.contains(it) } || "love" in tokens) return MusicMood.ROMANTIC
        if (chillKeywords.any { text.contains(it) }) return MusicMood.CHILL_LOFI

        return MusicMood.ALL_ROUNDER
    }

    private fun tokenizeWords(text: String): Set<String> {
        return text.split(Regex("""[^a-z0-9\u0900-\u0DFF]+"""))
            .filter { it.isNotBlank() }
            .toSet()
    }

    fun getContextualSearchQueries(seedSong: Song, seedVibe: VibeClassification): List<String> {
        val queries = mutableListOf<String>()
        val cleanArtist = ArtistIdentityNormalizer.extractArtists(seedSong.artist).firstOrNull().orEmpty()
        val langPrefix = seedVibe.language.searchKeyword

        if (cleanArtist.isNotBlank()) {
            if (langPrefix.isNotBlank()) {
                queries.add("$cleanArtist $langPrefix songs")
            } else {
                queries.add("$cleanArtist songs")
            }
        }

        val moodTag = when (seedVibe.mood) {
            MusicMood.ROMANTIC -> "romantic melody songs"
            MusicMood.CHILL_LOFI -> "acoustic chill songs"
            MusicMood.BREAKUP_SAD -> "sad melody songs"
            MusicMood.TRIP_VIBES -> "party dance hits"
            MusicMood.RAP_HIPHOP -> "hip hop rap songs"
            MusicMood.DEVOTIONAL -> "devotional songs"
            MusicMood.ALL_ROUNDER -> "melody hits"
        }

        if (langPrefix.isNotBlank()) {
            queries.add("$langPrefix $moodTag")
            queries.add("$langPrefix trending songs")
        } else if (cleanArtist.isBlank()) {
            queries.add("trending melody songs")
        }

        return queries.distinct()
    }

    fun rankAndFilterRecommendations(
        candidates: List<Song>,
        seedSong: Song,
        seedVibe: VibeClassification,
        limit: Int = 15
    ): List<Song> {
        val seedCanon = ArtistIdentityNormalizer.canonicalTrackIdentity(seedSong)
        val seenCanon = HashSet<String>().apply { add(seedCanon) }

        return candidates
            .asSequence()
            .filter { it.id != seedSong.id && MusicContentClassifier.classify(it).isMusicTrack }
            .filter { cand ->
                val canon = ArtistIdentityNormalizer.canonicalTrackIdentity(cand)
                seenCanon.add(canon)
            }
            .mapNotNull { cand ->
                val candLang = detectLanguage(cand.title, cand.artist, cand.album, cand.language)
                if (seedVibe.language != MusicLanguage.OTHER && candLang != MusicLanguage.OTHER && candLang != seedVibe.language) {
                    return@mapNotNull null
                }
                val candMood = detectMood(cand.title, cand.artist, cand.album)
                if (seedVibe.mood == MusicMood.ROMANTIC &&
                    (candMood == MusicMood.TRIP_VIBES || candMood == MusicMood.RAP_HIPHOP || candMood == MusicMood.DEVOTIONAL)
                ) {
                    return@mapNotNull null
                }
                var score = 0
                if (candLang == seedVibe.language) score += 100
                if (candMood == seedVibe.mood) score += 50
                val seedArtists = ArtistIdentityNormalizer.extractArtists(seedSong.artist).map { ArtistIdentityNormalizer.canonicalKey(it) }.toSet()
                val candArtists = ArtistIdentityNormalizer.extractArtists(cand.artist).map { ArtistIdentityNormalizer.canonicalKey(it) }.toSet()
                if (seedArtists.any { it in candArtists }) score += 35
                cand to score
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .take(limit)
            .toList()
    }
}
