plugins {
    alias(kei.plugins.multisrc)
}

keiyoushi {
    baseVersionCode = 3

    // Galleries are /<slug>/, which a path pattern can't tell apart from listings; getMangasByUrl lists the listings
    deeplink {
        path("/..*")
    }
}
