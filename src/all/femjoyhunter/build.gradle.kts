import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Femjoy Hunter"
    versionCode = 0
    contentWarning = ContentWarning.NSFW
    theme = "masonry"

    source {
        lang = "all"
        baseUrl = "https://www.femjoyhunter.com"
    }

    // The theme's deeplink only covers the baseUrl host
    deeplink {
        host("femjoyhunter.com")
        path("/..*")
    }
}
