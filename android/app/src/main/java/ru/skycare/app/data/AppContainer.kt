package ru.skycare.app.data

import ru.skycare.app.data.api.RetrofitFactory
import ru.skycare.app.data.api.SkyCareApi

object AppContainer {
    val api: SkyCareApi by lazy { RetrofitFactory.create() }
}
