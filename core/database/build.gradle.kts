plugins {
    alias(libs.plugins.shenread.android.library)
    alias(libs.plugins.shenread.android.hilt)
    alias(libs.plugins.shenread.android.room)
}

android {
    namespace = "io.shenread.core.database"

    sourceSets {
        // MigrationTestHelper 要从 assets 读导出的 schema 来建旧版本库
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

// Room publishes schemas after KSP. Include the current version even on its first build.
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("AndroidTestAssets") }.configureEach {
    dependsOn("copyRoomSchemas")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    androidTestImplementation(libs.androidx.room.testing)
}
