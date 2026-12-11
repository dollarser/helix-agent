package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.provider.BuiltInModel
import com.hilex.provider.api.ModelCatalogResult
import org.junit.Assume.assumeTrue

internal fun requireLiveEvaluation() {
    val flag = InstrumentationRegistry.getArguments().getString("helixRealModel")
    assumeTrue(flag != null)
    require(flag == "true") { "Expected helixRealModel=true" }
}

internal suspend fun builtInEvaluationProvider(): String {
    val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    app.account.restore()
    check(app.account.signedIn.value) { "Built-in evaluation requires a signed-in test account" }
    val catalog = app.awaitAppContainer().providerService.refreshModelCatalog(BuiltInModel.PROVIDER_ID)
    check(catalog is ModelCatalogResult.Listed && BuiltInModel.MODEL_ID in catalog.models) {
        "Built-in evaluation model is unavailable"
    }
    return BuiltInModel.PROVIDER_ID
}
