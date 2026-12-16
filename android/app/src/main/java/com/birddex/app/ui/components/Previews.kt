package com.birddex.app.ui.components

import androidx.compose.ui.tooling.preview.PreviewFontScale
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.birddex.app.data.birds.Bird
import com.birddex.app.data.gallery.GallerySighting
import com.birddex.app.data.sightings.Sighting

/** Multi-preview covering light/dark themes and system font scales. */
@PreviewLightDark
@PreviewFontScale
annotation class BirdDexPreview

/** Sample domain objects for Compose previews. */
internal object PreviewFixtures {

    val rainbowLorikeet = bird(
        id = 24,
        name = "Rainbow Lorikeet",
        scientificName = "Trichoglossus moluccanus",
        slug = "rainbow_lorikeet",
        wingspan = "38–42 cm",
        length = "25–30 cm",
        weight = "120–157 g",
        conservationStatus = "Least Concern",
        habitat = "Rainforests, coastal bush, woodland, and urban parks and gardens.",
        diet = "Nectar, pollen, fruits, and seeds",
        callDescription = "Loud, rolling screech in flight and chattering while feeding.",
        funFact = "Its brush-tipped tongue is specialised for harvesting pollen and nectar from native blossoms.",
        rarityValue = "common",
        appearance = "Bright blue head and belly, green wings and back, orange-yellow breast.",
    )

    val laughingKookaburra = bird(
        id = 16,
        name = "Laughing Kookaburra",
        scientificName = "Dacelo novaeguineae",
        slug = "laughing_kookaburra",
        wingspan = "60–65 cm",
        length = "40–45 cm",
        weight = "310–480 g",
        conservationStatus = "Least Concern",
        habitat = "Open eucalypt forests, woodlands, and suburban parks.",
        diet = "Insects, lizards, small snakes, and rodents",
        callDescription = "Loud, echoing chorus resembling human laughter at dawn and dusk.",
        funFact = "The largest member of the kingfisher family, often living in family groups that defend a territory.",
        rarityValue = "uncommon",
        appearance = "Off-white head and belly with a dark eye-stripe, mottled brown wings and stout bill.",
    )

    val superbFairyWren = bird(
        id = 33,
        name = "Superb Fairy-wren",
        scientificName = "Malurus cyaneus",
        slug = "superb_fairy_wren",
        wingspan = "14–16 cm",
        length = "14 cm",
        weight = "8–13 g",
        conservationStatus = "Least Concern",
        habitat = "Dense undergrowth in parks, gardens, and scrubland.",
        diet = "Small insects and spiders",
        callDescription = "High-pitched, rapid musical trill.",
        funFact = "Breeding males pluck yellow flower petals to display to females.",
        rarityValue = "rare",
        appearance = "Breeding males show vivid cobalt-blue crown and cheeks with a black mask.",
    )

    val sampleBirds: List<Bird> = listOf(rainbowLorikeet, laughingKookaburra, superbFairyWren)

    val sampleSighting = sighting()

    val sampleGallerySighting = gallerySighting()

    fun bird(
        id: Int = 24,
        name: String = "Rainbow Lorikeet",
        scientificName: String = "Trichoglossus moluccanus",
        slug: String = "rainbow_lorikeet",
        wingspan: String? = "38–42 cm",
        length: String? = "25–30 cm",
        weight: String? = "120–157 g",
        conservationStatus: String? = "Least Concern",
        habitat: String? = "Urban parks, gardens, and coastal woodlands.",
        diet: String? = "Nectar, pollen, and fruit",
        callDescription: String? = "Loud screech in flight.",
        funFact: String? = "Uses a brush-tipped tongue to feed on nectar.",
        rarityValue: String? = "common",
        appearance: String? = "Blue head, green wings, orange chest.",
    ): Bird = Bird(
        id = id,
        name = name,
        scientificName = scientificName,
        slug = slug,
        wingspan = wingspan,
        length = length,
        weight = weight,
        conservationStatus = conservationStatus,
        habitat = habitat,
        diet = diet,
        callDescription = callDescription,
        funFact = funFact,
        rarityValue = rarityValue,
        appearance = appearance,
    )

    fun sighting(
        id: String = "sighting-1",
        bird: Bird = rainbowLorikeet,
        imageKey: String? = "images/preview/rainbow_lorikeet.jpg",
        imageUrl: String? = null,
        detectedAt: String? = "2026-11-18T03:12:45Z",
        notes: String? = "Spotted feeding in a flowering grevillea.",
        createdAt: String = "2026-11-18T03:12:45Z",
        isPublic: Boolean = true,
    ): Sighting = Sighting(
        id = id,
        birdId = bird.id,
        slug = bird.slug,
        birdName = bird.name,
        imageKey = imageKey,
        imageUrl = imageUrl,
        detectedAt = detectedAt,
        notes = notes,
        createdAt = createdAt,
        publicValue = isPublic,
    )

    fun gallerySighting(
        id: String = "gallery-1",
        bird: Bird = rainbowLorikeet,
        detectedAt: String? = "2026-11-18T03:12:45Z",
        notes: String? = "Spotted near the botanic gardens.",
        createdAt: String = "2026-11-18T03:12:45Z",
        userName: String? = "Jane Doe",
        imageUrl: String? = null,
    ): GallerySighting = GallerySighting(
        id = id,
        birdId = bird.id,
        birdName = bird.name,
        scientificName = bird.scientificName,
        slug = bird.slug,
        detectedAt = detectedAt,
        notes = notes,
        createdAt = createdAt,
        userName = userName,
        imageUrl = imageUrl,
    )
}
