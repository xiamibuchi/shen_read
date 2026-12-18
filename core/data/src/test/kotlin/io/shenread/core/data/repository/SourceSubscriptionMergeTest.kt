package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SourceSubscriptionMergeTest {
    private fun node(rule: String, name: String = "远端名", group: String = "远端分组", enabled: Boolean = true) = sourceNodes(
        """[{"bookSourceUrl":"https://source.test","bookSourceName":"$name","bookSourceGroup":"$group",
            "enabled":$enabled,"ruleContent":{"content":"$rule"}}]""",
    )

    @Test fun safeUpdatePreservesLocalManagementAndFirstConflictsRemainPending() {
        val before = node("old")
        val local = node("old", "本地名", "本地分组", false)
        val remote = node("new")
        val first = planSourceSubscriptionMerge(remote, local, emptyMap(), emptyList())
        assertThat(first.pending).hasSize(1)
        val next = planSourceSubscriptionMerge(remote, local, before, emptyList())
        val applied = next.applied.getValue("https://source.test")
        assertThat(applied["bookSourceName"].asString).isEqualTo("本地名")
        assertThat(applied["bookSourceGroup"].asString).isEqualTo("本地分组")
        assertThat(applied["enabled"].asBoolean).isFalse()
        assertThat(applied["ruleContent"].asJsonObject["content"].asString).isEqualTo("new")
    }

    @Test fun localEditsAndDivergentSubscriptionsAreNeverAutomaticallyOverwritten() {
        val baseline = node("old")
        assertThat(
            planSourceSubscriptionMerge(node("new"), node("local-edit"), baseline, emptyList()).pending,
        ).hasSize(1)
        assertThat(
            planSourceSubscriptionMerge(node("new"), baseline, baseline, listOf(node("other"))).pending,
        ).hasSize(1)
    }

    @Test fun newSourcesAreAddedAndMissingRemoteEntriesAreNotDeleted() {
        val emptyRemote = planSourceSubscriptionMerge(emptyMap(), node("local"), node("local"), emptyList())
        assertThat(emptyRemote.applied).isEmpty()
        val added = planSourceSubscriptionMerge(node("new"), emptyMap(), emptyMap(), emptyList())
        assertThat(added.applied).hasSize(1)
        assertThat(added.changed).isEqualTo(1)
    }
}
