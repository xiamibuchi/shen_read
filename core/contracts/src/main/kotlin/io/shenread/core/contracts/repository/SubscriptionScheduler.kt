package io.shenread.core.contracts.repository

interface SubscriptionScheduler {
    fun checkNow()
    fun downloadArticles(ids: List<String>, mode: String)
    fun resumeArticle(id: String)
    fun pauseArticle(id: String)
    fun retryArticles()
}
