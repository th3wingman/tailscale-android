// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.ui.view

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tailscale.ipn.R
import com.tailscale.ipn.mdm.MDMSettings
import com.tailscale.ipn.mdm.ShowHide
import com.tailscale.ipn.ui.components.ListItemExitNode
import com.tailscale.ipn.ui.components.ListItemSwitch
import com.tailscale.ipn.ui.dataSource.ExitNodePickerDataSourceImpl
import com.tailscale.ipn.ui.model.ExitNode
import com.tailscale.ipn.ui.model.Tailcfg
import com.tailscale.ipn.ui.util.AndroidTVUtil.isAndroidTV
import com.tailscale.ipn.ui.util.Lists
import com.tailscale.ipn.ui.util.LoadingIndicator
import com.tailscale.ipn.ui.util.itemsWithDividers
import com.tailscale.ipn.ui.viewModel.ExitNodePickerNav
import com.tailscale.ipn.ui.viewModel.ExitNodePickerViewModel
import com.tailscale.ipn.ui.viewModel.ExitNodePickerViewModelFactory
import com.tailscale.ipn.ui.viewModel.selected
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExitNodeWorkspace(
    searchTerm: String,
    nav: ExitNodePickerNav,
    modifier: Modifier = Modifier,
) {
  val dataSource = remember { ExitNodePickerDataSourceImpl() }
  val factory = remember(dataSource) { ExitNodePickerViewModelFactory(dataSource) }
  val viewModel: ExitNodePickerViewModel = viewModel(factory = factory)

  val netmap by dataSource.netmap.collectAsStateWithLifecycle()
  val tailnetExitNodes by viewModel.tailnetExitNodes.collectAsStateWithLifecycle()
  val mullvadExitNodesByCountryCode by
      viewModel.mullvadExitNodesByCountryCode.collectAsStateWithLifecycle()
  val mullvadExitNodeCount by viewModel.mullvadExitNodeCount.collectAsStateWithLifecycle()
  val anyActive by viewModel.anyActive.collectAsStateWithLifecycle()
  val shouldShowMullvadInfo by viewModel.shouldShowMullvadInfo.collectAsStateWithLifecycle()
  val isRunningExitNode by viewModel.isRunningExitNode.collectAsStateWithLifecycle()
  val allowLANAccess by dataSource.prefs.collectAsStateWithLifecycle()
  val showRunAsExitNode by MDMSettings.runExitNode.flow.collectAsStateWithLifecycle()
  val allowLanAccessMDMDisposition by
      MDMSettings.exitNodeAllowLANAccess.flow.collectAsStateWithLifecycle()
  val forcedExitNodeId by MDMSettings.exitNodeID.flow.collectAsStateWithLifecycle()
  val managedByOrgSetting by
      MDMSettings.managedByOrganizationName.flow.collectAsStateWithLifecycle()
  val actionScope = rememberCoroutineScope()
  val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
  var inspectedNodeId by rememberSaveable { mutableStateOf<String?>(null) }

  val filteredTailnetExitNodes =
      remember(tailnetExitNodes, searchTerm) {
        filterTailnetExitNodes(tailnetExitNodes, searchTerm)
      }
  val inspectedExitNode = inspectedNodeId?.let { id -> tailnetExitNodes.find { it.id == id } }
  val inspectedPeer = inspectedNodeId?.let { id -> netmap?.getPeer(id) }
  val showNoResults = searchTerm.isNotBlank() && filteredTailnetExitNodes.isEmpty()

  LazyColumn(modifier = modifier, state = listState) {
    item(key = "header") {
      if (forcedExitNodeId.value != null) {
        val text =
            managedByOrgSetting.value?.let { stringResource(R.string.exit_node_mdm_orgname, it) }
                ?: stringResource(R.string.exit_node_mdm)
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        )
      } else {
        ListItemExitNode(
            node =
                ExitNode(
                    label = stringResource(R.string.none),
                    online = MutableStateFlow(true),
                    selected = !anyActive,
                ),
            forcedExitNodeId = forcedExitNodeId.value,
            isRunningExitNode = isRunningExitNode,
            setExitNode = { node ->
              actionScope.launch {
                LoadingIndicator.start()
                try {
                  viewModel.setExitNode(node)
                } finally {
                  LoadingIndicator.stop()
                }
              }
            },
        )
      }
      if (showRunAsExitNode.value == ShowHide.Show) {
        Lists.ItemDivider()
        RunAsExitNodeItem(
            onNavigateToRunAsExitNode = nav.onNavigateToRunAsExitNode,
            isRunningExitNode = isRunningExitNode,
            anyActive = anyActive,
        )
      }
    }

    item(key = "divider1") { Lists.SectionDivider() }

    if (showNoResults) {
      item(key = "no_results") { EmptyPortalState(stringResource(R.string.no_results)) }
    } else {
      itemsWithDividers(filteredTailnetExitNodes, key = { it.id!! }) { node ->
        ListItemExitNode(
            node = node,
            forcedExitNodeId = forcedExitNodeId.value,
            isRunningExitNode = isRunningExitNode,
            onRowClick = { inspectedNodeId = node.id },
        )
      }
    }

    if (mullvadExitNodeCount > 0) {
      item(key = "mullvad") {
        Lists.SectionDivider()
        MullvadItem(
            onNavigateToMullvad = nav.onNavigateToMullvad,
            count = mullvadExitNodesByCountryCode.size,
            selected = mullvadExitNodesByCountryCode.selected,
        )
      }
    } else if (shouldShowMullvadInfo) {
      item(key = "mullvad_info") {
        Lists.SectionDivider()
        MullvadInfoItem(onNavigateToMullvadInfo = nav.onNavigateToMullvadInfo)
      }
    }

    if (!allowLanAccessMDMDisposition.value.hiddenFromUser) {
      item(key = "allowLANAccess") {
        Lists.SectionDivider()
        ListItemSwitch(
            R.string.allow_lan_access,
            isOn = allowLANAccess?.ExitNodeAllowLANAccess == true,
            onToggle = {
              actionScope.launch {
                LoadingIndicator.start()
                try {
                  viewModel.toggleAllowLANAccess()
                } finally {
                  LoadingIndicator.stop()
                }
              }
            },
        )
      }
    }
  }

  inspectedExitNode?.let { exitNode ->
    ModalBottomSheet(
        onDismissRequest = { inspectedNodeId = null },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
      ExitNodeDetailsSheet(
          node = exitNode,
          peer = inspectedPeer,
          anyActive = anyActive,
          forcedExitNodeId = forcedExitNodeId.value,
          isRunningExitNode = isRunningExitNode,
          onDismiss = { inspectedNodeId = null },
          onSetExitNode = {
            actionScope.launch {
              LoadingIndicator.start()
              try {
                viewModel.setExitNode(it)
              } finally {
                LoadingIndicator.stop()
              }
            }
          },
      )
    }
  }
}

@Composable
private fun ExitNodeDetailsSheet(
    node: ExitNode,
    peer: Tailcfg.Node?,
    anyActive: Boolean,
    forcedExitNodeId: String?,
    isRunningExitNode: Boolean,
    onDismiss: () -> Unit,
    onSetExitNode: (ExitNode) -> Unit,
) {
  val online by node.online.collectAsStateWithLifecycle()
  val action =
      tailnetExitNodeAction(
          selected = node.selected,
          online = online,
          anyActive = anyActive,
          forcedExitNodeId = forcedExitNodeId,
          isRunningExitNode = isRunningExitNode,
      )
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .verticalScroll(rememberScrollState())
              .padding(horizontal = 20.dp, vertical = 8.dp)
              .padding(bottom = 20.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text(
        text = peer?.displayName ?: node.label,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState()),
    ) {
      if (peer == null) {
        ExitNodeBadge(if (online) R.string.online else R.string.offline)
      }
      if (node.selected) {
        ExitNodeBadge(R.string.selected)
      }
    }

    peer?.let { PeerRichInfo(peer = it, isTv = isAndroidTV()) }

    action?.let {
      Button(
          onClick = {
            onSetExitNode(
                when (it) {
                  TailnetExitNodeAction.Stop ->
                      ExitNode(online = MutableStateFlow(true), selected = false, label = "")
                  TailnetExitNodeAction.Use,
                  TailnetExitNodeAction.Switch -> node
                }
            )
          },
          modifier = Modifier.fillMaxWidth(),
      ) {
        Text(stringResource(tailnetExitNodeActionLabelRes(it)))
      }
    }
    Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
      Text(stringResource(R.string.back))
    }
  }
}

@Composable
private fun ExitNodeBadge(textRes: Int) {
  Box(
      modifier =
          Modifier.clip(MaterialTheme.shapes.large)
              .background(MaterialTheme.colorScheme.surfaceContainerHighest)
              .padding(horizontal = 10.dp, vertical = 6.dp)
  ) {
    Text(
        text = stringResource(textRes),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
  }
}

internal fun filterTailnetExitNodes(nodes: List<ExitNode>, searchTerm: String): List<ExitNode> {
  if (searchTerm.isBlank()) return nodes
  return nodes.filter { node ->
    listOf(node.label, node.city, node.country, node.countryCode)
        .filter { it.isNotBlank() }
        .any { it.contains(searchTerm, ignoreCase = true) }
  }
}

internal enum class TailnetExitNodeAction {
  Use,
  Switch,
  Stop,
}

internal fun tailnetExitNodeAction(
    selected: Boolean,
    online: Boolean,
    anyActive: Boolean,
    forcedExitNodeId: String?,
    isRunningExitNode: Boolean,
): TailnetExitNodeAction? {
  if (forcedExitNodeId != null || isRunningExitNode) {
    return null
  }
  if (selected) {
    return TailnetExitNodeAction.Stop
  }
  if (!online) {
    return null
  }
  return if (anyActive) TailnetExitNodeAction.Switch else TailnetExitNodeAction.Use
}

internal fun tailnetExitNodeActionLabelRes(action: TailnetExitNodeAction): Int =
    when (action) {
      TailnetExitNodeAction.Use -> R.string.use_exit_node
      TailnetExitNodeAction.Switch -> R.string.switch_exit_node
      TailnetExitNodeAction.Stop -> R.string.stop_using_exit_node
    }

internal fun exitNodeLocation(peer: Tailcfg.Node?): String? {
  val city = peer?.Hostinfo?.Location?.City?.takeIf { it.isNotBlank() }
  val country = peer?.Hostinfo?.Location?.Country?.takeIf { it.isNotBlank() }
  return listOfNotNull(city, country).distinct().joinToString(", ").ifBlank { null }
}
