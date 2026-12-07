// Versão do plugin: aumente a cada release para o app detectar a atualização.
version = 4

cloudstream {
    description = "Rede Canais HD (redecanaishd) - filmes e séries (PT-BR)"
    authors = listOf("ResearchCaseStudy")
    tvTypes = listOf("Movie", "TvSeries")
    language = "pt-br"
    iconUrl = "https://www.google.com/s2/favicons?domain=redecanaishd.center&sz=%size%"
    status = 3 // 0 = fora do ar, 1 = ok, 2 = lento, 3 = beta
}

android {
    namespace = "com.ninja2.redecanaishd"
    // Independente: não usa o shared/ (o player deste site é outro, não o /player3/ do Rede Canais)
}
