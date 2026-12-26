// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.ui.view

import com.tailscale.ipn.R
import com.tailscale.ipn.ui.model.ExitNode
import com.tailscale.ipn.ui.model.Tailcfg
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExitNodeWorkspaceTest {
  @Test
  fun filterTailnetExitNodesMatchesLabelAndLocation() {
    val nodes =
        listOf(
            ExitNode(
                id = "alpha",
                label = "Alpha",
                online = MutableStateFlow(true),
                selected = false,
            ),
            ExitNode(
                id = "berlin",
                label = "Gateway",
                online = MutableStateFlow(true),
                selected = false,
                city = "Berlin",
                country = "Germany",
                countryCode = "DE",
            ),
        )

    assertEquals(listOf("alpha"), filterTailnetExitNodes(nodes, "alp").map { it.id })
    assertEquals(listOf("berlin"), filterTailnetExitNodes(nodes, "germany").map { it.id })
    assertEquals(listOf("berlin"), filterTailnetExitNodes(nodes, "de").map { it.id })
  }

  @Test
  fun tailnetExitNodeActionCoversSelectedForcedOfflineAndServing() {
    assertEquals(
        TailnetExitNodeAction.Use,
        tailnetExitNodeAction(
            selected = false,
            online = true,
            anyActive = false,
            forcedExitNodeId = null,
            isRunningExitNode = false,
        ),
    )
    assertEquals(
        TailnetExitNodeAction.Switch,
        tailnetExitNodeAction(
            selected = false,
            online = true,
            anyActive = true,
            forcedExitNodeId = null,
            isRunningExitNode = false,
        ),
    )
    assertEquals(
        TailnetExitNodeAction.Stop,
        tailnetExitNodeAction(
            selected = true,
            online = true,
            anyActive = true,
            forcedExitNodeId = null,
            isRunningExitNode = false,
        ),
    )
    assertEquals(
        TailnetExitNodeAction.Stop,
        tailnetExitNodeAction(
            selected = true,
            online = false,
            anyActive = true,
            forcedExitNodeId = null,
            isRunningExitNode = false,
        ),
    )
    assertNull(
        tailnetExitNodeAction(
            selected = false,
            online = false,
            anyActive = false,
            forcedExitNodeId = null,
            isRunningExitNode = false,
        )
    )
    assertNull(
        tailnetExitNodeAction(
            selected = true,
            online = true,
            anyActive = true,
            forcedExitNodeId = "forced",
            isRunningExitNode = false,
        )
    )
    assertNull(
        tailnetExitNodeAction(
            selected = true,
            online = true,
            anyActive = true,
            forcedExitNodeId = null,
            isRunningExitNode = true,
        )
    )
  }

  @Test
  fun tailnetExitNodeActionLabelResMatchesAction() {
    assertEquals(R.string.use_exit_node, tailnetExitNodeActionLabelRes(TailnetExitNodeAction.Use))
    assertEquals(
        R.string.switch_exit_node,
        tailnetExitNodeActionLabelRes(TailnetExitNodeAction.Switch),
    )
    assertEquals(
        R.string.stop_using_exit_node,
        tailnetExitNodeActionLabelRes(TailnetExitNodeAction.Stop),
    )
  }

  @Test
  fun exitNodeLocationPrefersKnownCityAndCountry() {
    val peer =
        Tailcfg.Node(
            Hostinfo =
                Tailcfg.Hostinfo(
                    Location = Tailcfg.Location(City = "Paris", Country = "France"),
                )
        )

    assertEquals("Paris, France", exitNodeLocation(peer))
    assertEquals(
        "France",
        exitNodeLocation(
            peer.copy(Hostinfo = Tailcfg.Hostinfo(Location = Tailcfg.Location(Country = "France")))
        ),
    )
    assertNull(exitNodeLocation(Tailcfg.Node()))
  }
}
