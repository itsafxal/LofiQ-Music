package com.lofiq.feature.home.discovery

/**
 * Curated, canonical artist rosters per [MusicLanguage] used during Onboarding Step 2
 * and cold-start `Popular Artists` shelves. Never acts as synthetic listening history.
 */
object OnboardingCatalog {

    val SUPPORTED_LANGUAGES: List<MusicLanguage> = listOf(
        MusicLanguage.MALAYALAM,
        MusicLanguage.TAMIL,
        MusicLanguage.HINDI,
        MusicLanguage.ENGLISH,
        MusicLanguage.TELUGU,
        MusicLanguage.KANNADA,
        MusicLanguage.PUNJABI,
        MusicLanguage.BENGALI,
        MusicLanguage.MARATHI
    )

    private val ARTISTS_BY_LANGUAGE: Map<MusicLanguage, List<String>> = mapOf(
        MusicLanguage.MALAYALAM to listOf(
            "Sushin Shyam", "Jakes Bejoy", "Hesham Abdul Wahab", "Vineeth Sreenivasan",
            "Fejo", "Dabzee", "Vedan", "Neeraj Madhav", "Baby Jean", "ThirumaLi",
            "K.S. Chithra", "K.J. Yesudas", "Vidyasagar", "Gopi Sundar",
            "Shaan Rahman", "Deepak Dev", "Job Kurian", "Sithara Krishnakumar"
        ),
        MusicLanguage.TAMIL to listOf(
            "Anirudh Ravichander", "A.R. Rahman", "Yuvan Shankar Raja", "Sid Sriram",
            "Arivu", "Asal Kolaar", "Hiphop Tamizha", "Paal Dabba",
            "Harris Jayaraj", "Santhosh Narayanan", "G.V. Prakash Kumar", "Ilaiyaraaja",
            "S.P. Balasubrahmanyam", "Pradeep Kumar"
        ),
        MusicLanguage.HINDI to listOf(
            "Arijit Singh", "Shreya Ghoshal", "Pritam", "Sonu Nigam",
            "Divine", "KR\$NA", "Seedhe Maut", "Raftaar", "Badshah", "Hanumankind",
            "Atif Aslam", "Armaan Malik", "KK", "Vishal Mishra",
            "Jubin Nautiyal", "Sunidhi Chauhan", "Mohit Chauhan"
        ),
        MusicLanguage.TELUGU to listOf(
            "Devi Sri Prasad", "Thaman S", "Sid Sriram", "Anirudh Ravichander",
            "M.M. Keeravani", "Armaan Malik", "Shreya Ghoshal", "S.P. Balasubrahmanyam",
            "Roll Rida", "Rahul Sipligunj"
        ),
        MusicLanguage.KANNADA to listOf(
            "Sanjith Hegde", "Vijay Prakash", "Sonu Nigam", "Raghu Dixit",
            "Chandan Shetty", "Brodha V", "Shreya Ghoshal", "Charan Raj", "Vasuki Vaibhav"
        ),
        MusicLanguage.PUNJABI to listOf(
            "Diljit Dosanjh", "Karan Aujla", "AP Dhillon", "Guru Randhawa",
            "Honey Singh", "Shubh", "Sidhu Moose Wala", "Bohemia"
        ),
        MusicLanguage.BENGALI to listOf(
            "Anupam Roy", "Arijit Singh", "Shreya Ghoshal", "Rupam Islam",
            "Anjan Dutt", "Monali Thakur"
        ),
        MusicLanguage.MARATHI to listOf(
            "Ajay-Atul", "Shreya Ghoshal", "Avadhoot Gupte", "Sonu Nigam",
            "MC Stan", "Shreyas Sagvekar", "Priyanka Barve"
        ),
        MusicLanguage.ENGLISH to listOf(
            "The Weeknd", "Taylor Swift", "Dua Lipa", "Ed Sheeran",
            "Kendrick Lamar", "Drake", "Eminem", "Travis Scott", "J. Cole",
            "Coldplay", "Billie Eilish", "Bruno Mars", "Post Malone", "Ariana Grande"
        )
    )

    fun suggestedArtistsForLanguages(languages: List<MusicLanguage>, limit: Int = 24): List<String> {
        val targetLangs = if (languages.isNotEmpty()) languages else listOf(
            MusicLanguage.MALAYALAM,
            MusicLanguage.TAMIL,
            MusicLanguage.HINDI,
            MusicLanguage.ENGLISH
        )
        return targetLangs
            .flatMap { ARTISTS_BY_LANGUAGE[it].orEmpty() }
            .map { ArtistIdentityNormalizer.canonicalDisplayName(it) }
            .distinctBy { ArtistIdentityNormalizer.canonicalKey(it) }
            .take(limit)
    }
}
