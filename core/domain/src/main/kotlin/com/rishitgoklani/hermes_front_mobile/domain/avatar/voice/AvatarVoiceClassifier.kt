package com.rishitgoklani.hermes_front_mobile.domain.avatar.voice

/** A voice guess: the archetype, how sure (0..1) and the cues that decided it (shown on the Avatars screen and logged). */
data class VoiceGuess(val archetype: VoiceArchetype, val confidence: Float, val reasons: List<String> = emptyList())

/**
 * Guesses what an avatar should sound like from its [AvatarTraits]. VRM metadata has no gender field, so this weighs cues:
 * names (title, file name; English and Japanese words and given names), VRoid structure (F00_/M00_ base materials, bust and skirt bones),
 * clothing and grooming (skirt, ribbon, beard), creature and mascot words (banana, skull, pigeon, muscle...), low-poly mascot builds,
 * and body proportions (narrow stylised shoulders versus bulky ones). A lady becomes an anime girl; an absurd character becomes a big, heavy voice.
 */
object AvatarVoiceClassifier {
    /** Bump when the rules change, so cached guesses are made again. */
    const val VERSION = 1

    private class Score { var female = 0f; var male = 0f; var heavy = 0f; var robot = 0f; var kid = 0f; var young = 0f; val reasons = ArrayList<String>() }

    fun classify(t: AvatarTraits): VoiceGuess {
        val s = Score()
        val nameText = (t.names).joinToString(" ")
        val nameTokens = tokens(nameText)
        val partText = (t.nodes + t.meshes + t.materials + t.images).joinToString(" ")
        val partTokens = tokens(partText)

        fun hit(words: Set<String>, cjk: Set<String>, text: String, toks: Set<String>): String? =
            words.firstOrNull { w -> if (w.length <= 4) w in toks else toks.any { it == w || it.startsWith(w) } } ?: cjk.firstOrNull { it in text }

        // Names: the strongest single cue.
        hit(FEMALE_WORDS, FEMALE_CJK, nameText, nameTokens)?.let { s.female += 3f; s.reasons += "name: $it" }
        hit(FEMALE_NAMES, FEMALE_NAMES_CJK, nameText, nameTokens)?.let { s.female += 3f; s.reasons += "female name: $it" }
        hit(MALE_WORDS, MALE_CJK, nameText, nameTokens)?.let { s.male += 3f; s.reasons += "name: $it" }
        hit(MALE_NAMES, MALE_NAMES_CJK, nameText, nameTokens)?.let { s.male += 3f; s.reasons += "male name: $it" }
        val creature = hit(HEAVY_WORDS, HEAVY_CJK, nameText, nameTokens)
        creature?.let { s.heavy += 5f; s.reasons += "creature or object: $it" }
        hit(ROBOT_WORDS, ROBOT_CJK, nameText, nameTokens)?.let { s.robot += 5f; s.reasons += "robot: $it" }
        hit(KID_WORDS, KID_CJK, nameText, nameTokens)?.let { s.kid += 4f; s.reasons += "kid: $it" }
        hit(YOUNG_MALE_WORDS, emptySet(), nameText, nameTokens)?.let { s.young += 2f }
        if (t.author.lowercase().let { a -> MASCOT_AUTHORS.any { it in a } }) { s.heavy += 3f; s.reasons += "mascot maker: ${t.author}" }

        // VRoid bases: F00_ is the female base body, M00_ the male one (N00_ is the newer neutral naming and says nothing).
        val parts = t.materials + t.images
        if (parts.any { it.startsWith("F00_") }) { s.female += 4f; s.reasons += "VRoid female base" }
        if (parts.any { it.startsWith("M00_") }) { s.male += 4f; s.reasons += "VRoid male base" }

        // Body and clothing.
        if (t.nodes.any { BUST.containsMatchIn(it) }) { s.female += 2f; s.reasons += "bust bones" }
        if (SKIRT.containsMatchIn(partText)) { s.female += 2f; s.reasons += "skirt" }
        FEMALE_CLOTHES.firstOrNull { it in partTokens || partTokens.any { p -> p.startsWith(it) } }?.let { s.female += 1f; s.reasons += it }
        if (BEARD.containsMatchIn(partText)) { s.male += 3f; s.reasons += "beard" }
        if (t.nodes.count { HAIR.containsMatchIn(it) } >= 20) s.female += 0.5f
        if (t.nodes.any { MUSCLE.containsMatchIn(it) }) { s.heavy += 1f; s.reasons += "muscles" }

        // A low-poly game character: one mesh, one or two textures, only mouth shapes and a blink.
        val talkOnly = t.expressions.isNotEmpty() && t.expressions.all { it.lowercase() in VISEMES_AND_BLINK }
        if (t.meshes.size == 1 && t.textureCount <= 2 && (talkOnly || t.expressions.size <= 6)) { s.heavy += 2f; s.reasons += "low-poly mascot build" }

        // Proportions (scale-free): stylised slim figures, realistic adults, bulky mascots.
        t.shoulderRatio?.let { r ->
            when {
                r >= 0.30f -> { s.heavy += 2f; s.reasons += "bulky shape" }
                r >= 0.27f -> s.heavy += 1f
                r in 0.205f..0.27f && s.female == 0f -> { s.male += 2f; s.reasons += "broad shoulders" }
                r <= 0.17f -> { s.female += 1.5f; s.reasons += "slim stylised shape" }
            }
        }
        return decide(s)
    }

    private fun decide(s: Score): VoiceGuess {
        val guess = when {
            s.robot >= 4f && s.robot >= s.heavy && s.robot > s.female -> VoiceArchetype.Robot to s.robot
            // A creature beats a weak gender cue, but a "devil girl" with a female build stays a girl.
            s.heavy >= 4f && s.heavy > s.female + 1f && s.heavy > s.male + 1f -> VoiceArchetype.HeavyCharacter to s.heavy
            s.kid >= 4f && s.kid >= s.heavy -> VoiceArchetype.Kid to s.kid
            s.female >= 2f && s.female > s.male -> VoiceArchetype.AnimeGirl to s.female
            s.male >= 2f && s.male > s.female -> (if (s.young >= 1f) VoiceArchetype.Boy else VoiceArchetype.Man) to s.male
            s.heavy >= 2f -> VoiceArchetype.HeavyCharacter to s.heavy
            else -> return VoiceGuess(VoiceArchetype.Neutral, 0f, s.reasons.take(MAX_REASONS))
        }
        val (archetype, top) = guess
        val rivals = listOf(s.female, s.male, s.heavy, s.robot, s.kid).sortedDescending()
        val second = if (rivals.first() == top) rivals[1] else rivals.first()
        val confidence = ((top - second.coerceAtMost(top)) / (top + 2f) + top / (top + 6f)).coerceIn(0.05f, 1f) / 1.35f
        return VoiceGuess(archetype, (Math.round(confidence.coerceIn(0f, 1f) * 100) / 100f), s.reasons.distinct().take(MAX_REASONS))
    }

    private const val MAX_REASONS = 4

    /** Lowercase word tokens, with camelCase ("CoolBanana") and digits split off. */
    internal fun tokens(text: String): Set<String> =
        text.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2").lowercase()
            .split(Regex("[^a-z]+")).filter { it.length >= 2 }.toSet()

    private val BUST = Regex("bust|breast|胸", RegexOption.IGNORE_CASE)
    private val SKIRT = Regex("skirt|スカート", RegexOption.IGNORE_CASE)
    private val BEARD = Regex("beard|mustache|moustache|goatee|髭|ひげ|ヒゲ", RegexOption.IGNORE_CASE)
    private val HAIR = Regex("hair|髪", RegexOption.IGNORE_CASE)
    private val MUSCLE = Regex("muscle|筋肉", RegexOption.IGNORE_CASE)
    private val VISEMES_AND_BLINK = setOf("a", "i", "u", "e", "o", "aa", "ih", "ou", "ee", "oh", "blink", "blink_l", "blink_r", "blinkleft", "blinkright", "neutral")
    private val FEMALE_CLOTHES = listOf("ribbon", "dress", "bikini", "twintail", "ponytail", "heels", "tiara", "hairpin", "bra", "swimsuit")
    private val MASCOT_AUTHORS = listOf("polygonal mind")

    private val FEMALE_WORDS = setOf("girl", "gal", "lady", "ladies", "woman", "women", "female", "waifu", "princess", "queen", "empress", "duchess", "maid", "nun", "witch",
        "sorceress", "priestess", "goddess", "idol", "sister", "sis", "aunt", "mother", "mom", "mommy", "grandma", "granny", "miss", "mrs", "madam", "chan", "hime",
        "onee", "oneesan", "ojou", "kunoichi", "bride", "heroine", "schoolgirl", "shoujo", "musume", "joshi")
    private val FEMALE_CJK = setOf("少女", "女の子", "女子", "娘", "ガール", "姫", "ひめ", "メイド", "魔女", "巫女", "シスター", "お姉", "ちゃん", "嬢", "妹", "女性", "彼女")
    private val FEMALE_NAMES = setOf("alice", "amelia", "amy", "anna", "annie", "aria", "ariel", "ava", "bella", "belle", "chloe", "clara", "daisy", "diana", "elena", "eliza",
        "ella", "ellie", "elsa", "emily", "emma", "eva", "fern", "fiona", "freya", "grace", "hannah", "iris", "isabella", "ivy", "jane", "jasmine", "julia", "kate", "katie",
        "lara", "laura", "lena", "lily", "lisa", "lucy", "luna", "maria", "mary", "maya", "mia", "mila", "nina", "nora", "olivia", "penny", "rachel", "rose", "ruby", "sara",
        "sarah", "sophia", "sophie", "stella", "vera", "violet", "zoe", "zara", "aiko", "akane", "akari", "akemi", "aoi", "asuka", "asuna", "ayaka", "ayame", "ayano", "chika",
        "chiyo", "emi", "emilia", "frieren", "hana", "hanako", "haruhi", "haruka", "haruna", "hikari", "hitomi", "honoka", "iroha", "kaede", "kana", "kanna", "kaori", "kasumi",
        "kiritan", "kizuna", "kotone", "kurisu", "kyoko", "madoka", "mai", "mami", "mana", "megumi", "megumin", "mei", "miho", "miki", "mikasa", "miku", "mio", "misaki",
        "misato", "mitsuki", "miyu", "momo", "nanami", "natsuki", "nezuko", "noa", "nozomi", "reina", "rem", "rika", "riko", "rin", "rina", "rumi", "saki", "sakura", "sayaka",
        "sayuri", "shiori", "suzu", "teto", "tomoe", "tomoko", "tsubaki", "yui", "yuka", "yukari", "yuki", "yumi", "yuna", "yuzu", "zunko")
    private val FEMALE_NAMES_CJK = setOf("いろは", "イロハ", "はるな", "ハルナ", "榛名", "春奈", "さくら", "サクラ", "桜", "みく", "ミク", "初音", "ゆい", "結衣", "ゆかり", "あかり", "ずんこ", "きりたん", "花子", "美咲")
    private val MALE_WORDS = setOf("boy", "guy", "man", "men", "male", "gentleman", "gent", "king", "emperor", "prince", "lord", "duke", "sir", "mr", "mister", "dude", "bro",
        "brother", "uncle", "father", "dad", "daddy", "grandpa", "gramps", "husband", "monk", "butler", "kun", "shounen", "danshi", "ojisan", "oniisan")
    private val MALE_CJK = setOf("男の子", "男性", "少年", "王子", "お兄", "兄", "おじ", "爺", "執事", "くん", "ボーイ", "男")
    private val YOUNG_MALE_WORDS = setOf("boy", "kun", "shounen", "prince", "danshi")
    private val MALE_NAMES = setOf("adam", "arthur", "ben", "bob", "carl", "daniel", "david", "eric", "felix", "frank", "fred", "george", "harry", "henry", "jack", "jake",
        "james", "joe", "john", "kevin", "leo", "liam", "louis", "luke", "mark", "max", "mike", "nick", "noah", "oliver", "oscar", "paul", "peter", "ray", "ryan", "steve",
        "tom", "tony", "victor", "daichi", "daiki", "goku", "haruto", "hayato", "himmel", "hiro", "hiroshi", "ichiro", "jiro", "kaito", "kazuki", "ken", "kenji", "kenta",
        "kouta", "luffy", "naoki", "naruto", "ren", "riku", "ryo", "ryota", "ryu", "sasuke", "satoshi", "shota", "sota", "souta", "stark", "takashi", "takeshi", "taro",
        "tatsuya", "yamato", "yusuke", "yuto", "zoro")
    private val MALE_NAMES_CJK = setOf("太郎", "健", "翔", "蓮")
    private val HEAVY_WORDS = setOf("banana", "apple", "fruit", "veggie", "potato", "tomato", "carrot", "onion", "eggplant", "pumpkin", "mushroom", "cactus", "pickle", "burger",
        "pizza", "taco", "donut", "sushi", "egg", "bread", "toast", "cheese", "cookie", "skull", "skeleton", "bones", "zombie", "mummy", "ghost", "ghoul", "monster", "beast",
        "creature", "demon", "devil", "imp", "goblin", "gremlin", "orc", "ogre", "troll", "golem", "giant", "titan", "kaiju", "dragon", "dino", "dinosaur", "trex", "lizard",
        "frog", "toad", "fish", "shark", "whale", "octopus", "squid", "crab", "bug", "beetle", "spider", "snail", "slug", "worm", "bird", "pigeon", "crow", "raven", "chicken",
        "rooster", "duck", "goose", "penguin", "owl", "parrot", "turkey", "bear", "panda", "gorilla", "ape", "monkey", "pig", "boar", "cow", "bull", "goat", "sheep", "llama",
        "alpaca", "horse", "donkey", "camel", "hippo", "rhino", "elephant", "moose", "walrus", "slime", "blob", "alien", "martian", "cube", "trash", "toilet", "sock", "rock",
        "muscle", "muscular", "macho", "buff", "brute", "beefy", "chunky", "sumo", "wrestler", "barbarian", "clown", "jester", "mascot", "plush", "teddy", "puppet", "gnome",
        "dwarf", "yeti", "bigfoot", "sasquatch", "minotaur", "cyclops", "kraken", "cthulhu")
    private val HEAVY_CJK = setOf("鳩", "はと", "ハト", "骸骨", "がいこつ", "ガイコツ", "ドクロ", "髑髏", "バナナ", "怪獣", "怪物", "モンスター", "鬼", "悪魔", "デビル", "ゾンビ", "おばけ",
        "お化け", "オバケ", "ゴースト", "ドラゴン", "恐竜", "ゴリラ", "マッスル", "筋肉", "ムキムキ", "マッチョ", "力士", "スライム", "エイリアン", "宇宙人", "カエル", "サメ", "タコ",
        "ペンギン", "ニワトリ", "パンダ", "ブタ", "ゴブリン", "オーク", "ゴーレム", "巨人", "ゆるキャラ", "着ぐるみ")
    private val ROBOT_WORDS = setOf("robot", "robo", "mech", "mecha", "android", "cyborg", "droid", "bot", "automaton")
    private val ROBOT_CJK = setOf("ロボ", "メカ", "アンドロイド", "機械")
    private val KID_WORDS = setOf("kid", "kids", "child", "children", "chibi", "baby", "toddler", "youngster")
    private val KID_CJK = setOf("子供", "こども", "子ども", "ちび", "チビ", "ベビー")
}
