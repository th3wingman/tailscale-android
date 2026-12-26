// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause
package com.tailscale.ipn.ui.view

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tailscale.ipn.App
import com.tailscale.ipn.R
import com.tailscale.ipn.mdm.MDMSettings
import com.tailscale.ipn.mdm.ShowHide
import com.tailscale.ipn.ui.model.Ipn
import com.tailscale.ipn.ui.model.IpnLocal
import com.tailscale.ipn.ui.model.Netmap
import com.tailscale.ipn.ui.model.Permissions
import com.tailscale.ipn.ui.model.ServiceDetails
import com.tailscale.ipn.ui.model.Tailcfg
import com.tailscale.ipn.ui.navigation.Links
import com.tailscale.ipn.ui.theme.customErrorContainer
import com.tailscale.ipn.ui.theme.disabled
import com.tailscale.ipn.ui.theme.minTextSize
import com.tailscale.ipn.ui.theme.searchBarColors
import com.tailscale.ipn.ui.theme.short
import com.tailscale.ipn.ui.theme.surfaceContainerListItem
import com.tailscale.ipn.ui.theme.warning
import com.tailscale.ipn.ui.theme.warningListItem
import com.tailscale.ipn.ui.util.AndroidTVUtil.isAndroidTV
import com.tailscale.ipn.ui.util.AutoResizingText
import com.tailscale.ipn.ui.util.Lists
import com.tailscale.ipn.ui.util.LoadingIndicator
import com.tailscale.ipn.ui.util.PeerSet
import com.tailscale.ipn.ui.util.PeerSet.Companion.FAVORITES_ID
import com.tailscale.ipn.ui.util.httpURL
import com.tailscale.ipn.ui.util.itemsWithDividers
import com.tailscale.ipn.ui.util.openExternalUri
import com.tailscale.ipn.ui.util.set
import com.tailscale.ipn.ui.util.sshTarget
import com.tailscale.ipn.ui.util.withPinnedSection
import com.tailscale.ipn.jit.JitLink
import com.tailscale.ipn.ui.view.jit.JitApprovalsEntry
import com.tailscale.ipn.ui.viewModel.AppViewModel
import com.tailscale.ipn.ui.viewModel.ExitNodePickerNav
import com.tailscale.ipn.ui.viewModel.IpnViewModel.NodeState
import com.tailscale.ipn.ui.viewModel.MainViewModel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

// Navigation actions for the MainView
data class MainViewNavigation(
    val onNavigateToSettings: () -> Unit,
    val onNavigateToPeerDetails: (Tailcfg.Node) -> Unit,
    val onNavigateToExitNodes: () -> Unit,
    val onNavigateToHealth: () -> Unit,
    val onNavigateToApprovals: () -> Unit = {},
    val exitNodePickerNav: ExitNodePickerNav,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainView(
    loginAtUrl: (String) -> Unit,
    navigation: MainViewNavigation,
    viewModel: MainViewModel,
) {
  val currentPingDevice by viewModel.pingViewModel.peer.collectAsState()
  val healthIcon by viewModel.healthIcon.collectAsState()

  LoadingIndicator.Wrap {
    Scaffold(contentWindowInsets = WindowInsets.statusBars) { paddingInsets ->
      Column(modifier = Modifier.fillMaxSize().padding(paddingInsets)) {
        val isPrepared by viewModel.isVpnPrepared.collectAsState()
        val isOn by viewModel.vpnToggleState.collectAsState()
        val state by viewModel.ipnState.collectAsState()
        val user by viewModel.loggedInUser.collectAsState()
        val stateVal by viewModel.stateRes.collectAsState(initial = R.string.placeholder)
        val stateStr = stringResource(id = stateVal)
        val netmap by viewModel.netmap.collectAsState()
        val showExitNodePicker by MDMSettings.exitNodesPicker.flow.collectAsState()
        val disableToggle by MDMSettings.forceEnabled.flow.collectAsState()
        val isToggleInProgress by viewModel.isToggleInProgress.collectAsState()
        var selectedScopeName by rememberSaveable { mutableStateOf<String?>(null) }
        var sidebarExpandedOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
        val useAdaptiveRunningPortal = state == Ipn.State.Running && !isAndroidTV()
        val hideHeader = (isAndroidTV() && state == Ipn.State.NeedsLogin)

        Column(modifier = Modifier.fillMaxSize()) {
          if (!useAdaptiveRunningPortal) {
            ListItem(
                colors = MaterialTheme.colorScheme.surfaceContainerListItem,
                leadingContent = {
                  if (!hideHeader) {
                    TintedSwitch(
                        checked = isOn,
                        enabled =
                            !disableToggle.value &&
                                !isToggleInProgress, // Disable switch if toggle is in progress
                        onCheckedChange = { desiredState -> viewModel.toggleVpn(desiredState) },
                        modifier = Modifier.semantics { contentDescription = stateStr },
                    )
                  }
                },
                headlineContent = {
                  user?.NetworkProfile?.tailnetNameForDisplay()?.let { domain ->
                    AutoResizingText(
                        text = domain,
                        style = MaterialTheme.typography.titleMedium.short,
                        minFontSize = MaterialTheme.typography.minTextSize,
                        overflow = TextOverflow.Ellipsis,
                    )
                  }
                },
                supportingContent = {
                  if (!hideHeader) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                      Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = stateStr, style = MaterialTheme.typography.bodyMedium.short)
                        healthIcon?.let {
                          Spacer(modifier = Modifier.size(4.dp))
                          IconButton(
                              onClick = { navigation.onNavigateToHealth() },
                              modifier = Modifier.size(16.dp),
                          ) {
                            Icon(
                                painterResource(id = it),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.error,
                            )
                          }
                        }
                      }
                      if (state == Ipn.State.Running && showExitNodePicker.value == ShowHide.Show) {
                        ExitNodeStatus(
                            navAction = navigation.onNavigateToExitNodes,
                            viewModel = viewModel,
                        )
                      }
                    }
                  }
                },
                trailingContent = {
                  Box(
                      modifier = Modifier.padding(8.dp),
                      contentAlignment = Alignment.CenterEnd,
                  ) {
                    when (user) {
                      null -> SettingsButton { navigation.onNavigateToSettings() }
                      else -> {
                        Avatar(
                            profile = user,
                            size = 36,
                            isTv = isAndroidTV(),
                            { navigation.onNavigateToSettings() },
                            isFocusable = true,
                        )
                      }
                    }
                  }
                },
            )
          }

          if (!useAdaptiveRunningPortal) {
            JitApprovalsEntry(onClick = navigation.onNavigateToApprovals)
          }

          when (state) {
            Ipn.State.Running -> {
              viewModel.maybeRequestVpnPermission()
              LaunchVpnPermissionIfNeeded(viewModel)
              PromptForMissingPermissions(viewModel)

              if (useAdaptiveRunningPortal) {
                RunningPortalView(
                    navigation = navigation,
                    viewModel = viewModel,
                    stateStr = stateStr,
                    healthIcon = healthIcon,
                    selectedScopeName = selectedScopeName,
                    onSelectedScopeChange = { selectedScopeName = it },
                    sidebarExpandedOverride = sidebarExpandedOverride,
                    onSidebarExpandedOverrideChange = { sidebarExpandedOverride = it },
                )
              } else {
                val showKeyExpiry by viewModel.showExpiry.collectAsState()
                if (showKeyExpiry) {
                  netmap?.let { ExpiryNotification(netmap = it, action = { viewModel.login() }) }
                }
                val pending by viewModel.pendingTaildrop.pendingItems.collectAsState()
                if (pending.isNotEmpty()) {
                  TaildropBannerView(viewModel = viewModel.pendingTaildrop)
                }
              }
            }
            Ipn.State.NoState,
            Ipn.State.Starting -> StartingView()
            else -> {
              ConnectView(
                  state,
                  isPrepared,
                  // If Tailscale is stopping, don't automatically restart; wait for user to take
                  // action (eg, if the user connected to another VPN).
                  state != Ipn.State.Stopping,
                  user,
                  { viewModel.toggleVpn(desiredState = !isOn) },
                  { viewModel.login() },
                  loginAtUrl,
                  netmap?.SelfNode,
                  { viewModel.showVPNPermissionLauncherIfUnauthorized() },
              )
            }
          }
        }
      }
      currentPingDevice?.let { _ ->
        ModalBottomSheet(
            onDismissRequest = { viewModel.onPingDismissal() },
            sheetState =
                rememberModalBottomSheetState(
                    skipPartiallyExpanded = true,
                ),
        ) {
          PingView(model = viewModel.pingViewModel)
        }
      }
      val showPendingSheet by
          viewModel.pendingTaildrop.isPresentingPendingItemsList.collectAsState()
      if (showPendingSheet) {
        ModalBottomSheet(
            onDismissRequest = {
              viewModel.pendingTaildrop.isPresentingPendingItemsList.value = false
            }
        ) {
          InlineShareListSheet(viewModel = viewModel.pendingTaildrop)
        }
      }
    }
  }
}

@Composable
fun TaildropDirectoryPickerPrompt() {
  val uriHandler = LocalUriHandler.current
  Column(
      verticalArrangement = Arrangement.spacedBy(8.dp),
      horizontalAlignment = Alignment.Start,
  ) {
    Text(text = stringResource(id = R.string.taildrop_directory_picker_body))
    Text(
        text = stringResource(id = R.string.taildrop_directory_picker_info),
        modifier = Modifier.clickable { uriHandler.openUri(Links.TAILDROP_KB_URL) },
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline,
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun TaildropDirectoryPickerPromptPreview() {
  TaildropDirectoryPickerPrompt()
}

@Composable
private fun LaunchVpnPermissionIfNeeded(viewModel: MainViewModel) {
  val lifecycleOwner = LocalLifecycleOwner.current
  val shouldRequest by viewModel.requestVpnPermission.collectAsState()
  LaunchedEffect(shouldRequest) {
    if (!shouldRequest) return@LaunchedEffect
    // Defer showing permission launcher until activity is resumed to avoid silent RESULT_CANCELED
    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      viewModel.showVPNPermissionLauncherIfUnauthorized()
    }
  }
}

@Composable
private fun ExitNodeStatus(navAction: () -> Unit, viewModel: MainViewModel) {
  val nodeState by viewModel.nodeState.collectAsState()
  val maybePrefs by viewModel.prefs.collectAsState()
  val netmap by viewModel.netmap.collectAsState()
  val managedByOrganization by viewModel.managedByOrganization.collectAsState()
  val prefs = maybePrefs ?: return
  val chosenExitNodeId = prefs.activeExitNodeID ?: prefs.selectedExitNodeID
  val exitNodePeer = chosenExitNodeId?.let { id -> netmap?.Peers?.find { it.StableID == id } }
  val name = exitNodePeer?.exitNodeName
  val actionLabelRes =
      when (nodeState) {
        NodeState.OFFLINE_DISABLED,
        NodeState.ACTIVE_NOT_RUNNING -> R.string.enable
        NodeState.RUNNING_AS_EXIT_NODE -> R.string.stop
        NodeState.ACTIVE_AND_RUNNING,
        NodeState.OFFLINE_ENABLED,
        NodeState.OFFLINE_MDM -> R.string.disable
        else -> null
      }
  val titleRes =
      if (
          nodeState == NodeState.OFFLINE_ENABLED ||
              nodeState == NodeState.OFFLINE_DISABLED ||
              nodeState == NodeState.OFFLINE_MDM
      ) {
        R.string.exit_node_offline
      } else {
        R.string.exit_node
      }
  val summary =
      when (nodeState) {
        NodeState.NONE -> stringResource(id = R.string.none)
        NodeState.RUNNING_AS_EXIT_NODE -> stringResource(id = R.string.running_exit_node)
        else -> name ?: stringResource(id = R.string.none)
      }
  val containerColor =
      when (nodeState) {
        NodeState.OFFLINE_ENABLED,
        NodeState.OFFLINE_DISABLED,
        NodeState.OFFLINE_MDM -> MaterialTheme.colorScheme.customErrorContainer.copy(alpha = 0.35f)
        NodeState.RUNNING_AS_EXIT_NODE -> MaterialTheme.colorScheme.warning.copy(alpha = 0.18f)
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
      }

  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(12.dp))
              .background(containerColor)
              .clickable { navAction() }
              .padding(horizontal = 12.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
          text = stringResource(titleRes),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = summary,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            imageVector = Icons.Outlined.ArrowDropDown,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (nodeState == NodeState.OFFLINE_MDM) {
        Text(
            text =
                managedByOrganization.value?.let {
                  stringResource(R.string.exit_node_offline_mdm_orgname, it)
                } ?: stringResource(R.string.exit_node_offline_mdm),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    actionLabelRes?.let { labelRes ->
      Box(
          modifier =
              Modifier.clip(RoundedCornerShape(999.dp))
                  .background(
                      when (nodeState) {
                        NodeState.OFFLINE_ENABLED,
                        NodeState.OFFLINE_DISABLED,
                        NodeState.OFFLINE_MDM -> MaterialTheme.colorScheme.customErrorContainer
                        NodeState.RUNNING_AS_EXIT_NODE -> MaterialTheme.colorScheme.warning
                        NodeState.ACTIVE_NOT_RUNNING ->
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                        else -> MaterialTheme.colorScheme.surfaceContainer
                      }
                  )
                  .clickable {
                    if (nodeState == NodeState.RUNNING_AS_EXIT_NODE) {
                      viewModel.setRunningExitNode(false)
                    } else {
                      viewModel.toggleExitNode()
                    }
                  }
                  .padding(horizontal = 10.dp, vertical = 6.dp)
      ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelMedium,
            color =
                when (nodeState) {
                  NodeState.OFFLINE_ENABLED,
                  NodeState.OFFLINE_DISABLED,
                  NodeState.OFFLINE_MDM,
                  NodeState.RUNNING_AS_EXIT_NODE -> Color.White
                  NodeState.ACTIVE_NOT_RUNNING -> MaterialTheme.colorScheme.onPrimaryContainer
                  else -> MaterialTheme.colorScheme.onSurface
                },
        )
      }
    }
  }
}

@Composable
private fun SettingsButton(action: () -> Unit) {
  IconButton(modifier = Modifier.size(24.dp), onClick = { action() }) {
    Icon(
        Icons.Outlined.Settings,
        contentDescription = "Open settings",
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

@Composable
private fun StartingView() {
  Column(
      modifier = Modifier.fillMaxSize(),
      verticalArrangement = Arrangement.Center,
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    TailscaleLogoView(
        animated = true,
        usesOnBackgroundColors = false,
        Modifier.size(40.dp).alpha(0.3f),
    )
  }
}

@Composable
fun ConnectView(
    state: Ipn.State,
    isPrepared: Boolean,
    shouldStartAutomatically: Boolean,
    user: IpnLocal.LoginProfile?,
    connectAction: () -> Unit,
    loginAction: () -> Unit,
    loginAtUrlAction: (String) -> Unit,
    selfNode: Tailcfg.Node?,
    showVPNPermissionLauncher: () -> Unit,
) {
  LaunchedEffect(isPrepared) {
    if (!isPrepared && shouldStartAutomatically) {
      showVPNPermissionLauncher()
    }
  }

  Row(
      horizontalArrangement = Arrangement.Center,
      modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
          modifier = Modifier.padding(16.dp).widthIn(max = 420.dp).fillMaxWidth(),
          verticalArrangement =
              Arrangement.spacedBy(
                  8.dp,
                  alignment = Alignment.CenterVertically,
              ),
          horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        if (!isPrepared) {
          TailscaleLogoView(modifier = Modifier.size(50.dp))
          Spacer(modifier = Modifier.size(1.dp))
          Text(
              text = stringResource(id = R.string.welcome_to_tailscale),
              style = MaterialTheme.typography.titleMedium,
              textAlign = TextAlign.Center,
          )
          Text(
              stringResource(R.string.give_permissions),
              style = MaterialTheme.typography.titleSmall,
              textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.size(1.dp))
          PrimaryActionButton(onClick = connectAction) {
            Text(
                text = stringResource(id = R.string.connect),
                fontSize = MaterialTheme.typography.titleMedium.fontSize,
            )
          }
        } else if (state == Ipn.State.NeedsMachineAuth) {
          Icon(
              modifier = Modifier.size(40.dp),
              imageVector = Icons.Outlined.Lock,
              contentDescription = "Device requires authentication",
          )
          Text(
              text = stringResource(id = R.string.machine_auth_required),
              style = MaterialTheme.typography.titleMedium,
              textAlign = TextAlign.Center,
          )
          Text(
              text = stringResource(id = R.string.machine_auth_explainer),
              style = MaterialTheme.typography.bodyMedium,
              textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.size(1.dp))

          selfNode?.let {
            PrimaryActionButton(onClick = { loginAtUrlAction(it.nodeAdminUrl) }) {
              Text(
                  text = stringResource(id = R.string.open_admin_console),
                  fontSize = MaterialTheme.typography.titleMedium.fontSize,
              )
            }
          }
        } else if (state != Ipn.State.NeedsLogin && user != null && !user.isEmpty()) {
          Icon(
              painter = painterResource(id = R.drawable.power),
              contentDescription = null,
              modifier = Modifier.size(40.dp),
              tint = MaterialTheme.colorScheme.disabled,
          )
          Text(
              text = stringResource(id = R.string.not_connected),
              fontSize = MaterialTheme.typography.titleMedium.fontSize,
              fontWeight = FontWeight.SemiBold,
              textAlign = TextAlign.Center,
              fontFamily = MaterialTheme.typography.titleMedium.fontFamily,
          )
          Text(
              buildAnnotatedString {
                append(stringResource(id = R.string.connect_to_tailnet_prefix))
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                append(user.NetworkProfile?.tailnetNameForDisplay() ?: "")
                pop()
                append(stringResource(id = R.string.connect_to_tailnet_suffix))
              },
              fontSize = MaterialTheme.typography.titleMedium.fontSize,
              fontWeight = FontWeight.Normal,
              textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.size(1.dp))
          PrimaryActionButton(onClick = connectAction) {
            Text(
                text = stringResource(id = R.string.connect),
                fontSize = MaterialTheme.typography.titleMedium.fontSize,
            )
          }
        } else {
          TailscaleLogoView(modifier = Modifier.size(50.dp))
          Spacer(modifier = Modifier.size(1.dp))
          Text(
              text = stringResource(id = R.string.welcome_to_tailscale),
              style = MaterialTheme.typography.titleMedium,
              textAlign = TextAlign.Center,
          )
          Text(
              stringResource(R.string.login_to_join_your_tailnet),
              style = MaterialTheme.typography.titleSmall,
              textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.size(1.dp))
          PrimaryActionButton(onClick = loginAction) {
            Text(
                text = stringResource(id = R.string.log_in),
                fontSize = MaterialTheme.typography.titleMedium.fontSize,
            )
          }
        }
      }
    }
  }
}

@Preview(showBackground = true)
@Composable
private fun ConnectViewPreview() {
  var isPrepared by remember { mutableStateOf(false) }
  var showUser by remember { mutableStateOf(false) }
  var showNode by remember { mutableStateOf(false) }
  var showState by remember { mutableStateOf(false) }
  var state by remember { mutableStateOf(Ipn.State.NoState) }
  val user =
      IpnLocal.LoginProfile(
          ID = "id",
          Name = "name",
          Key = "key",
          UserProfile = Tailcfg.UserProfile(ID = -1),
          NetworkProfile = null,
          LocalUserID = "id",
          ControlURL = null,
      )

  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState()),
    ) {
      Button(onClick = { isPrepared = !isPrepared }) { Text("Prepared: $isPrepared") }
      Button(onClick = { showState = true }) {
        Text("State: $state")
        DropdownMenu(expanded = showState, onDismissRequest = { showState = false }) {
          Ipn.State.entries.forEach { entry ->
            DropdownMenuItem(text = { Text("$entry") }, onClick = { state = entry })
          }
        }
      }
      Button(onClick = { showUser = !showUser }) { Text("User: $showUser") }
      Button(onClick = { showNode = !showNode }) { Text("Node: $showNode") }
    }

    ConnectView(
        state = state,
        isPrepared = isPrepared,
        shouldStartAutomatically = false,
        user = if (showUser) user else null,
        connectAction = {},
        loginAction = {},
        loginAtUrlAction = {},
        selfNode = if (showNode) Tailcfg.Node() else null,
        showVPNPermissionLauncher = {},
    )
  }
}

private enum class PortalScope {
  Machines,
  Services,
  ExitNodes,
}

private enum class PortalNavigationMode {
  Drawer,
  Rail,
  Sidebar,
}

private fun String?.toPortalScopeOrNull(): PortalScope? = runCatching {
  this?.let(PortalScope::valueOf)
}
    .getOrNull()

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun RunningPortalView(
    navigation: MainViewNavigation,
    viewModel: MainViewModel,
    stateStr: String,
    healthIcon: Int?,
    selectedScopeName: String?,
    onSelectedScopeChange: (String?) -> Unit,
    sidebarExpandedOverride: Boolean?,
    onSidebarExpandedOverrideChange: (Boolean?) -> Unit,
) {
  val isOn by viewModel.vpnToggleState.collectAsState()
  val user by viewModel.loggedInUser.collectAsState()
  val netmap by viewModel.netmap.collectAsState()
  val allPeerSets by viewModel.peers.collectAsState()
  val searchedPeerSets by viewModel.searchViewPeers.collectAsState()
  val favorites by viewModel.favorites.collectAsState()
  val searchTermStr by viewModel.searchTerm.collectAsState()
  val expandedPeer by viewModel.expandedMenuPeer.collectAsState()
  val services by viewModel.services.collectAsState()
  val magicDNSSuffix by viewModel.magicDNSSuffix.collectAsState()
  val sshRequest by viewModel.sshRequest.collectAsState()
  val showKeyExpiry by viewModel.showExpiry.collectAsState()
  val pending by viewModel.pendingTaildrop.pendingItems.collectAsState()
  val maybePrefs by viewModel.prefs.collectAsState()
  val nodeState by viewModel.nodeState.collectAsState()
  val showExitNodePicker by MDMSettings.exitNodesPicker.flow.collectAsState()
  val disableToggle by MDMSettings.forceEnabled.flow.collectAsState()
  val isToggleInProgress by viewModel.isToggleInProgress.collectAsState()

  val peerList =
      if (searchTermStr.isBlank()) {
        allPeerSets
      } else {
        searchedPeerSets.withPinnedSection(favorites?.deviceIds.orEmpty())
      }
  val filteredServices =
      remember(services, magicDNSSuffix, searchTermStr) {
        filterServices(services, magicDNSSuffix, searchTermStr)
      }
  val workspaceScope =
      when (val savedScope = selectedScopeName.toPortalScopeOrNull()) {
        PortalScope.ExitNodes -> {
          if (showExitNodePicker.value == ShowHide.Show) PortalScope.ExitNodes
          else if (allPeerSets.isEmpty()) PortalScope.Services else PortalScope.Machines
        }
        null -> if (allPeerSets.isEmpty()) PortalScope.Services else PortalScope.Machines
        else -> savedScope
      }
  val chosenExitNodeId = maybePrefs?.activeExitNodeID ?: maybePrefs?.selectedExitNodeID
  val exitNodePeer = chosenExitNodeId?.let { id -> netmap?.Peers?.find { it.StableID == id } }
  val exitNodeSummary =
      when (nodeState) {
        NodeState.NONE -> stringResource(R.string.none)
        NodeState.RUNNING_AS_EXIT_NODE -> stringResource(R.string.running_exit_node)
        else -> exitNodePeer?.exitNodeName ?: stringResource(R.string.none)
      }
  val tailnetName = user?.NetworkProfile?.tailnetNameForDisplay()
  val toolbarTitle =
      stringResource(
          when (workspaceScope) {
            PortalScope.Machines -> R.string.machines
            PortalScope.Services -> R.string.services
            PortalScope.ExitNodes -> R.string.exit_nodes
          }
      )

  val renderedPeers =
      remember(peerList) {
        peerList.flatMap { peerSet -> peerSet.nodes.map { peer -> peerSet.id to peer } }
      }
  val duplicateRenderedStableIDs =
      remember(renderedPeers) {
        renderedPeers.groupBy { (_, peer) -> peer.StableID }.filterValues { it.size > 1 }
      }
  val duplicateRenderedNodeIDs =
      remember(renderedPeers) {
        renderedPeers.groupBy { (_, peer) -> peer.ID }.filterValues { it.size > 1 }
      }
  val netmapPeers = netmap?.Peers.orEmpty()
  val self = netmap?.SelfNode
  val duplicateNetmapStableIDs =
      remember(netmapPeers) { netmapPeers.groupBy { it.StableID }.filterValues { it.size > 1 } }
  val duplicateNetmapNodeIDs =
      remember(netmapPeers) { netmapPeers.groupBy { it.ID }.filterValues { it.size > 1 } }
  val selfInPeersByStableID =
      remember(self, netmapPeers) {
        self != null && netmapPeers.any { it.StableID == self.StableID }
      }
  val selfInPeersByNodeID =
      remember(self, netmapPeers) { self != null && netmapPeers.any { it.ID == self.ID } }

  check(duplicateRenderedStableIDs.isEmpty()) {
    buildString {
      append("Duplicate StableIDs in MainView")
      append("; peerSets=${peerList.size}")
      append("; renderedPeers=${renderedPeers.size}")
      append("; netmapPeers=${netmapPeers.size}")
      append("; duplicateRenderedStableIDs=${duplicateRenderedStableIDs.keys}")
      append("; duplicateRenderedNodeIDs=${duplicateRenderedNodeIDs.keys}")
      append("; duplicateNetmapStableIDs=${duplicateNetmapStableIDs.keys}")
      append("; duplicateNetmapNodeIDs=${duplicateNetmapNodeIDs.keys}")
      append("; selfNodeID=${self?.ID}")
      append("; selfStableID=${self?.StableID}")
      append("; selfInPeersByNodeID=$selfInPeersByNodeID")
      append("; selfInPeersByStableID=$selfInPeersByStableID")
      append("; entries=")
      append(
          duplicateRenderedStableIDs.entries.joinToString("|") { (stableID, entries) ->
            "$stableID=[" +
                entries.joinToString(",") { (setUser, peer) ->
                  "nodeID=${peer.ID}" +
                      "/peerUser=${peer.User}" +
                      "/setUser=$setUser" +
                      "/self=${self?.ID == peer.ID}"
                } +
                "]"
          }
      )
      append("; duplicateRenderedNodeIDs=${duplicateRenderedNodeIDs.keys}")
    }
  }

  sshRequest?.let { SshUserDialog(target = it, onDismiss = viewModel::dismissSsh) }

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val navigationMode =
        when {
          maxWidth >= 600.dp && maxHeight >= 600.dp -> PortalNavigationMode.Sidebar
          maxWidth >= 720.dp && maxHeight < 600.dp -> PortalNavigationMode.Rail
          else -> PortalNavigationMode.Drawer
        }
    val isSidebarExpanded = sidebarExpandedOverride ?: true
    val sidebarWidth = if (isSidebarExpanded) 188.dp else 80.dp
    val horizontalSafeInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    val bottomNavInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(navigationMode) {
      if (navigationMode != PortalNavigationMode.Drawer && drawerState.isOpen) {
        drawerState.close()
      }
    }

    val selectScope: (PortalScope) -> Unit = { scope ->
      onSelectedScopeChange(scope.name)
      if (navigationMode == PortalNavigationMode.Drawer) {
        coroutineScope.launch { drawerState.close() }
      }
    }
    val openExitNodes = { selectScope(PortalScope.ExitNodes) }
    val openSettings = {
      navigation.onNavigateToSettings()
      if (navigationMode == PortalNavigationMode.Drawer) {
        coroutineScope.launch { drawerState.close() }
      }
    }

    val compactContent: @Composable () -> Unit = {
      Column(
          modifier =
              Modifier.fillMaxSize()
                  .windowInsetsPadding(horizontalSafeInsets)
                  .background(MaterialTheme.colorScheme.surface),
      ) {
        CompactPortalToolbar(
            title = toolbarTitle,
            tailnetName = tailnetName,
            stateStr = stateStr,
            healthIcon = healthIcon,
            isOn = isOn,
            toggleEnabled = !disableToggle.value && !isToggleInProgress,
            onToggle = { desiredState -> viewModel.toggleVpn(desiredState) },
            onHealthClick = navigation.onNavigateToHealth,
            onOpenNavigation =
                if (navigationMode == PortalNavigationMode.Drawer) {
                  { coroutineScope.launch { drawerState.open() } }
                } else {
                  null
                },
            query = searchTermStr,
            onSearch = viewModel::searchPeers,
        )
        if (showKeyExpiry) {
          netmap?.let { ExpiryNotification(netmap = it, action = { viewModel.login() }) }
        }
        if (pending.isNotEmpty()) {
          TaildropBannerView(viewModel = viewModel.pendingTaildrop)
        }
        CompactPortalContent(
            selectedScope = workspaceScope,
            peerList = peerList,
            netmap = netmap,
            expandedPeer = expandedPeer,
            filteredServices = filteredServices,
            magicDNSSuffix = magicDNSSuffix,
            viewModel = viewModel,
            onNavigateToPeerDetails = navigation.onNavigateToPeerDetails,
            exitNodePickerNav = navigation.exitNodePickerNav,
            modifier = Modifier.weight(1f),
        )
      }
    }

    val sidebarContent: @Composable () -> Unit = {
      Row(
          modifier =
              Modifier.fillMaxSize()
                  .windowInsetsPadding(horizontalSafeInsets)
                  .background(MaterialTheme.colorScheme.surface)
      ) {
        PortalNavigationPane(
            modifier =
                Modifier.width(sidebarWidth)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceDim)
                    .windowInsetsPadding(bottomNavInsets),
            expanded = isSidebarExpanded,
            showConnectionCard = true,
            showCollapseButton = true,
            user = user,
            stateStr = stateStr,
            healthIcon = healthIcon,
            isOn = isOn,
            toggleEnabled = !disableToggle.value && !isToggleInProgress,
            onToggle = { desiredState -> viewModel.toggleVpn(desiredState) },
            onHealthClick = navigation.onNavigateToHealth,
            selectedScope = workspaceScope,
            machineCount = peerList.sumOf { it.nodes.size },
            serviceCount = filteredServices.size,
            showExitNodeDestination = showExitNodePicker.value == ShowHide.Show,
            exitNodeSummary = exitNodeSummary,
            onSelectScope = selectScope,
            onExitNodesClick = openExitNodes,
            onSettingsClick = openSettings,
            onApprovalsClick = navigation.onNavigateToApprovals,
            onCollapseToggle = { onSidebarExpandedOverrideChange(!isSidebarExpanded) },
        )
        Box(
            modifier =
                Modifier.fillMaxHeight()
                    .width(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant)
        )
        Column(
            modifier =
                Modifier.weight(1f)
                    .fillMaxHeight()
                    .windowInsetsPadding(bottomNavInsets)
                    .background(MaterialTheme.colorScheme.surface),
        ) {
          PortalWorkspaceToolbar(
              title = toolbarTitle,
              query = searchTermStr,
              onSearch = viewModel::searchPeers,
          )
          if (showKeyExpiry) {
            netmap?.let { ExpiryNotification(netmap = it, action = { viewModel.login() }) }
          }
          if (pending.isNotEmpty()) {
            TaildropBannerView(viewModel = viewModel.pendingTaildrop)
          }
          if (workspaceScope == PortalScope.ExitNodes) {
            ExitNodeWorkspace(
                searchTerm = searchTermStr,
                nav = navigation.exitNodePickerNav,
                modifier = Modifier.fillMaxSize(),
            )
          } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
              when (workspaceScope) {
                PortalScope.Machines -> {
                  item(key = "machine_columns") {
                    PortalTableHeader(
                        firstLabel = stringResource(R.string.name),
                        secondLabel = stringResource(R.string.address),
                        thirdLabel = stringResource(R.string.status),
                    )
                  }
                  if (peerList.isEmpty()) {
                    item(key = "machines_empty") {
                      EmptyPortalState(
                          stringResource(
                              if (searchTermStr.isNotBlank()) R.string.no_results
                              else R.string.no_machines
                          )
                      )
                    }
                  } else {
                    machineTableSections(
                        peerList = peerList,
                        netmap = netmap,
                        expandedPeer = expandedPeer,
                        viewModel = viewModel,
                        onNavigateToPeerDetails = navigation.onNavigateToPeerDetails,
                    )
                  }
                }
                PortalScope.Services -> {
                  item(key = "service_columns") {
                    PortalTableHeader(
                        firstLabel = stringResource(R.string.name),
                        secondLabel = stringResource(R.string.protocol),
                        thirdLabel = stringResource(R.string.port),
                    )
                  }
                  if (filteredServices.isEmpty()) {
                    item(key = "services_empty") {
                      EmptyPortalState(
                          stringResource(
                              if (searchTermStr.isNotBlank()) R.string.no_results
                              else R.string.no_services
                          )
                      )
                    }
                  } else {
                    itemsWithDividers(filteredServices, key = { "service_table_${it.Name}" }) {
                        service ->
                      ServiceTableRow(
                          service = service,
                          magicDNSSuffix = magicDNSSuffix,
                          viewModel = viewModel,
                      )
                    }
                  }
                }
                PortalScope.ExitNodes -> Unit
              }
            }
          }
        }
      }
    }

    when (navigationMode) {
      PortalNavigationMode.Drawer -> {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
              ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceDim) {
                PortalNavigationPane(
                    modifier = Modifier.fillMaxHeight().width(320.dp),
                    expanded = true,
                    showConnectionCard = true,
                    showCollapseButton = false,
                    user = user,
                    stateStr = stateStr,
                    healthIcon = healthIcon,
                    isOn = isOn,
                    toggleEnabled = !disableToggle.value && !isToggleInProgress,
                    onToggle = { desiredState -> viewModel.toggleVpn(desiredState) },
                    onHealthClick = navigation.onNavigateToHealth,
                    selectedScope = workspaceScope,
                    machineCount = peerList.sumOf { it.nodes.size },
                    serviceCount = filteredServices.size,
                    showExitNodeDestination = showExitNodePicker.value == ShowHide.Show,
                    exitNodeSummary = exitNodeSummary,
                    onSelectScope = selectScope,
                    onExitNodesClick = openExitNodes,
                    onSettingsClick = openSettings,
                    onApprovalsClick = navigation.onNavigateToApprovals,
                )
              }
            },
        ) {
          compactContent()
        }
      }
      PortalNavigationMode.Rail -> {
        Row(
            modifier =
                Modifier.fillMaxSize()
                    .windowInsetsPadding(horizontalSafeInsets)
                    .background(MaterialTheme.colorScheme.surface)
        ) {
          PortalNavigationPane(
              modifier =
                  Modifier.width(80.dp)
                      .fillMaxHeight()
                      .background(MaterialTheme.colorScheme.surfaceDim)
                      .windowInsetsPadding(bottomNavInsets),
              expanded = false,
              showConnectionCard = false,
              showCollapseButton = false,
              user = user,
              stateStr = stateStr,
              healthIcon = healthIcon,
              isOn = isOn,
              toggleEnabled = !disableToggle.value && !isToggleInProgress,
              onToggle = { desiredState -> viewModel.toggleVpn(desiredState) },
              onHealthClick = navigation.onNavigateToHealth,
              selectedScope = workspaceScope,
              machineCount = peerList.sumOf { it.nodes.size },
              serviceCount = filteredServices.size,
              showExitNodeDestination = showExitNodePicker.value == ShowHide.Show,
              exitNodeSummary = exitNodeSummary,
              onSelectScope = selectScope,
              onExitNodesClick = openExitNodes,
              onSettingsClick = openSettings,
              onApprovalsClick = navigation.onNavigateToApprovals,
          )
          Box(
              modifier =
                  Modifier.fillMaxHeight()
                      .width(1.dp)
                      .background(MaterialTheme.colorScheme.outlineVariant)
          )
          Box(modifier = Modifier.weight(1f)) { compactContent() }
        }
      }
      PortalNavigationMode.Sidebar -> sidebarContent()
    }
  }
}

@Composable
private fun PortalNavigationPane(
    modifier: Modifier = Modifier,
    expanded: Boolean,
    showConnectionCard: Boolean,
    showCollapseButton: Boolean,
    user: IpnLocal.LoginProfile?,
    stateStr: String,
    healthIcon: Int?,
    isOn: Boolean,
    toggleEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onHealthClick: () -> Unit,
    selectedScope: PortalScope,
    machineCount: Int,
    serviceCount: Int,
    showExitNodeDestination: Boolean,
    exitNodeSummary: String,
    onSelectScope: (PortalScope) -> Unit,
    onExitNodesClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onApprovalsClick: () -> Unit = {},
    onCollapseToggle: (() -> Unit)? = null,
) {
  Column(modifier = modifier.padding(vertical = 12.dp)) {
    if (showCollapseButton && onCollapseToggle != null) {
      Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        if (expanded) {
          Text(
              text = stringResource(R.string.app_name),
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(start = 12.dp),
              maxLines = 1,
          )
        } else {
          Spacer(modifier = Modifier.size(48.dp))
        }
        IconButton(onClick = onCollapseToggle, modifier = Modifier.size(48.dp)) {
          Icon(
              imageVector =
                  if (expanded) Icons.AutoMirrored.Outlined.ArrowBack
                  else Icons.AutoMirrored.Outlined.ArrowForward,
              contentDescription =
                  stringResource(
                      if (expanded) R.string.collapse_navigation else R.string.expand_navigation
                  ),
          )
        }
      }
      HorizontalDivider(modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
    }

    LazyColumn(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 8.dp),
    ) {
      if (showConnectionCard) {
        item(key = "portal_connection") {
          PortalConnectionCard(
              expanded = expanded,
              user = user,
              stateStr = stateStr,
              healthIcon = healthIcon,
              isOn = isOn,
              toggleEnabled = toggleEnabled,
              onToggle = onToggle,
              onHealthClick = onHealthClick,
          )
        }
      }
      item(key = "portal_nav_machines") {
        PortalSidebarItem(
            title = stringResource(R.string.machines),
            supportingText = machineCount.toString(),
            selected = selectedScope == PortalScope.Machines,
            expanded = expanded,
            iconRes = R.drawable.computer,
            onClick = { onSelectScope(PortalScope.Machines) },
        )
      }
      item(key = "portal_nav_services") {
        PortalSidebarItem(
            title = stringResource(R.string.services),
            supportingText = serviceCount.toString(),
            selected = selectedScope == PortalScope.Services,
            expanded = expanded,
            iconRes = R.drawable.globe,
            onClick = { onSelectScope(PortalScope.Services) },
        )
      }
      item(key = "portal_nav_approvals") {
        val jit by JitLink.state.collectAsState()
        PortalSidebarItem(
            title = "Access approvals",
            supportingText =
                if (jit.approvalCount == 0) (if (jit.profileId == null) "Not paired" else "")
                else jit.approvalCount.toString(),
            selected = false,
            expanded = expanded,
            imageVector = Icons.Outlined.CheckCircle,
            onClick = onApprovalsClick,
        )
      }
      if (showExitNodeDestination) {
        item(key = "portal_nav_exit") {
          PortalSidebarItem(
              title = stringResource(R.string.exit_nodes),
              supportingText = exitNodeSummary,
              selected = selectedScope == PortalScope.ExitNodes,
              expanded = expanded,
              imageVector = Icons.Outlined.Lock,
              onClick = onExitNodesClick,
          )
        }
      }
    }

    PortalSettingsItem(user = user, expanded = expanded, onClick = onSettingsClick)
  }
}

@Composable
private fun PortalConnectionCard(
    expanded: Boolean,
    user: IpnLocal.LoginProfile?,
    stateStr: String,
    healthIcon: Int?,
    isOn: Boolean,
    toggleEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onHealthClick: () -> Unit,
) {
  Column(
      modifier =
          Modifier.padding(horizontal = 8.dp)
              .fillMaxWidth()
              .clip(RoundedCornerShape(16.dp))
              .background(MaterialTheme.colorScheme.surfaceContainerHighest)
              .padding(horizontal = if (expanded) 12.dp else 8.dp, vertical = 12.dp),
      horizontalAlignment = if (expanded) Alignment.Start else Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    if (expanded) {
      user?.NetworkProfile?.tailnetNameForDisplay()?.let { domain ->
        AutoResizingText(
            text = domain,
            style = MaterialTheme.typography.titleMedium.short,
            minFontSize = MaterialTheme.typography.minTextSize,
            overflow = TextOverflow.Ellipsis,
        )
      }
    }
    TintedSwitch(
        checked = isOn,
        enabled = toggleEnabled,
        onCheckedChange = onToggle,
        modifier = Modifier.semantics { contentDescription = stateStr },
    )
    Text(
        text = stateStr,
        style =
            if (expanded) MaterialTheme.typography.bodySmall
            else MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = if (expanded) 1 else 2,
        textAlign = if (expanded) TextAlign.Start else TextAlign.Center,
    )
    healthIcon?.let {
      IconButton(onClick = onHealthClick, modifier = Modifier.size(48.dp)) {
        Icon(
            painter = painterResource(id = it),
            contentDescription = stringResource(R.string.health_warnings),
            tint = MaterialTheme.colorScheme.error,
        )
      }
    }
  }
}

@Composable
private fun PortalSidebarItem(
    title: String,
    supportingText: String,
    selected: Boolean,
    expanded: Boolean,
    iconRes: Int? = null,
    imageVector: ImageVector? = null,
    onClick: () -> Unit,
) {
  Row(
      modifier =
          Modifier.padding(horizontal = 8.dp)
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .clip(RoundedCornerShape(14.dp))
              .background(
                  if (selected) MaterialTheme.colorScheme.surfaceContainerHighest
                  else Color.Transparent
              )
              .semantics { this.selected = selected }
              .clickable(onClick = onClick)
              .padding(horizontal = if (expanded) 12.dp else 0.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = if (expanded) Arrangement.spacedBy(12.dp) else Arrangement.Center,
  ) {
    when {
      iconRes != null -> {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = if (expanded) null else title,
            modifier = Modifier.size(18.dp),
            tint =
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      imageVector != null -> {
        Icon(
            imageVector = imageVector,
            contentDescription = if (expanded) null else title,
            modifier = Modifier.size(18.dp),
            tint =
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    if (expanded) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = supportingText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun PortalSettingsItem(
    user: IpnLocal.LoginProfile?,
    expanded: Boolean,
    onClick: () -> Unit,
) {
  Row(
      modifier =
          Modifier.padding(horizontal = 8.dp)
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .clip(RoundedCornerShape(14.dp))
              .background(MaterialTheme.colorScheme.surfaceContainerHighest)
              .then(if (user == null) Modifier.clickable(onClick = onClick) else Modifier)
              .padding(horizontal = if (expanded) 12.dp else 0.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = if (expanded) Arrangement.spacedBy(12.dp) else Arrangement.Center,
  ) {
    if (user == null) {
      Icon(
          imageVector = Icons.Outlined.Settings,
          contentDescription = if (expanded) null else stringResource(R.string.profile_settings),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    } else {
      Avatar(
          profile = user,
          size = 32,
          isTv = false,
          action = onClick,
          isFocusable = false,
      )
    }
    if (expanded) {
      Text(
          text = stringResource(R.string.profile_settings),
          style = MaterialTheme.typography.titleSmall,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = if (user != null) Modifier.clickable(onClick = onClick) else Modifier,
      )
    }
  }
}

@Composable
private fun CompactPortalToolbar(
    title: String,
    tailnetName: String?,
    stateStr: String,
    healthIcon: Int?,
    isOn: Boolean,
    toggleEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onHealthClick: () -> Unit,
    onOpenNavigation: (() -> Unit)?,
    query: String,
    onSearch: (String) -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .padding(
                    start = if (onOpenNavigation != null) 4.dp else 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      onOpenNavigation?.let { openNavigation ->
        IconButton(onClick = openNavigation) {
          Icon(
              imageVector = Icons.Outlined.Menu,
              contentDescription = stringResource(R.string.open_navigation),
          )
        }
      }
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = tailnetName ?: stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleMedium.short,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
              text = stateStr,
              style = MaterialTheme.typography.bodySmall.short,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
          healthIcon?.let {
            IconButton(onClick = onHealthClick, modifier = Modifier.size(40.dp)) {
              Icon(
                  painter = painterResource(id = it),
                  contentDescription = stringResource(R.string.health_warnings),
                  modifier = Modifier.size(16.dp),
                  tint = MaterialTheme.colorScheme.error,
              )
            }
          }
        }
      }
      TintedSwitch(
          checked = isOn,
          enabled = toggleEnabled,
          onCheckedChange = onToggle,
          modifier = Modifier.semantics { contentDescription = stateStr },
      )
    }
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    CompactPortalSearchField(
        query = query,
        onSearch = onSearch,
        modifier = Modifier.fillMaxWidth(),
    )
    HorizontalDivider()
  }
}

@Composable
private fun PortalWorkspaceToolbar(
    title: String,
    query: String,
    onSearch: (String) -> Unit,
) {
  val focusManager = LocalFocusManager.current
  val searchContentDescription = stringResource(R.string.search)
  Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
    )
    OutlinedTextField(
        modifier =
            Modifier.widthIn(min = 220.dp, max = 360.dp).semantics {
              contentDescription = searchContentDescription
            },
        singleLine = true,
        shape = MaterialTheme.shapes.extraLarge,
        colors = MaterialTheme.colorScheme.searchBarColors,
        leadingIcon = { Icon(imageVector = Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = {
          if (query.isNotEmpty()) {
            IconButton(
                onClick = {
                  focusManager.clearFocus()
                  onSearch("")
                }
            ) {
              Icon(
                  imageVector = Icons.Outlined.Clear,
                  contentDescription = stringResource(R.string.clear_search),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        },
        placeholder = {
          Text(
              text = stringResource(R.string.search_ellipsis),
              style = MaterialTheme.typography.bodyMedium,
              maxLines = 1,
          )
        },
        value = query,
        onValueChange = onSearch,
    )
  }
  HorizontalDivider()
}

@Composable
private fun PortalTableHeader(
    firstLabel: String,
    secondLabel: String,
    thirdLabel: String,
) {
  Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
        text = firstLabel,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(1.4f),
    )
    Text(
        text = secondLabel,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(1f),
    )
    Text(
        text = thirdLabel,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(0.7f),
        textAlign = TextAlign.End,
    )
  }
  HorizontalDivider()
}

@OptIn(ExperimentalFoundationApi::class)
private fun LazyListScope.machineTableSections(
    peerList: List<PeerSet>,
    netmap: Netmap.NetworkMap?,
    expandedPeer: Tailcfg.Node?,
    viewModel: MainViewModel,
    onNavigateToPeerDetails: (Tailcfg.Node) -> Unit,
) {
  peerList.forEachIndexed { idx, peerSet ->
    if (idx != 0) {
      item(key = "machine_group_divider_${peerSet.id}") { Lists.ItemDivider() }
    }
    if (isAndroidTV()) {
      item(key = "machine_group_${peerSet.id}") { NodesSectionHeader(peerSet = peerSet) }
    } else {
      stickyHeader(key = "machine_group_${peerSet.id}") { NodesSectionHeader(peerSet = peerSet) }
    }
    itemsWithDividers(peerSet.nodes, key = { it.StableID }) { peer ->
      MachineTableRow(
          peer = peer,
          netmap = netmap,
          expandedPeer = expandedPeer,
          viewModel = viewModel,
          onNavigateToPeerDetails = onNavigateToPeerDetails,
      )
    }
  }
}

@Composable
private fun MachineTableRow(
    peer: Tailcfg.Node,
    netmap: Netmap.NetworkMap?,
    expandedPeer: Tailcfg.Node?,
    viewModel: MainViewModel,
    onNavigateToPeerDetails: (Tailcfg.Node) -> Unit,
) {
  val address = peer.Addresses?.firstOrNull()?.substringBefore('/') ?: "—"
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .defaultMinSize(minHeight = 56.dp)
              .combinedClickable(
                  onClick = { onNavigateToPeerDetails(peer) },
                  onLongClick = { viewModel.expandedMenuPeer.set(peer) },
              )
              .padding(horizontal = 20.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(
        modifier = Modifier.weight(1.4f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Box(
          modifier =
              Modifier.size(8.dp)
                  .background(
                      color = peer.connectedColor(netmap),
                      shape = RoundedCornerShape(percent = 50),
                  )
      )
      Text(
          text = peer.displayName,
          style = MaterialTheme.typography.titleMedium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
    }
    Text(
        text = address,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
    )
    Box(modifier = Modifier.weight(0.7f), contentAlignment = Alignment.CenterEnd) {
      Text(
          text = stringResource(peer.connectedStrRes(netmap)),
          style = MaterialTheme.typography.bodyMedium,
          color = peer.connectedColor(netmap),
          maxLines = 1,
          textAlign = TextAlign.End,
      )
      if (expandedPeer?.StableID == peer.StableID) {
        DeviceDropdownMenu(viewModel, peer, netmap)
      }
    }
  }
}

@Composable
private fun ServiceTableRow(
    service: ServiceDetails,
    magicDNSSuffix: String?,
    viewModel: MainViewModel,
) {
  var menuExpanded by remember { mutableStateOf(false) }
  val protocol = service.actionTypes.joinToString(", ").ifEmpty { "—" }
  val ports = service.Ports.orEmpty().joinToString(", ").ifEmpty { "—" }

  Row(
      modifier =
          Modifier.fillMaxWidth()
              .defaultMinSize(minHeight = 56.dp)
              .combinedClickable(
                  onClick = { menuExpanded = true },
                  onLongClick = { menuExpanded = true },
              )
              .padding(horizontal = 20.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Column(modifier = Modifier.weight(1.4f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
          text = service.label,
          style = MaterialTheme.typography.titleMedium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
      service.primaryAddress?.let { address ->
        Text(
            text = address,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
      }
    }
    Text(
        text = protocol,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
    )
    Box(modifier = Modifier.weight(0.7f), contentAlignment = Alignment.CenterEnd) {
      Text(
          text = ports,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          textAlign = TextAlign.End,
      )
      if (menuExpanded) {
        ServiceActionsDropdownMenu(service, magicDNSSuffix, viewModel) { menuExpanded = false }
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactPortalContent(
    selectedScope: PortalScope,
    peerList: List<PeerSet>,
    netmap: Netmap.NetworkMap?,
    expandedPeer: Tailcfg.Node?,
    filteredServices: List<ServiceDetails>,
    magicDNSSuffix: String?,
    viewModel: MainViewModel,
    onNavigateToPeerDetails: (Tailcfg.Node) -> Unit,
    exitNodePickerNav: ExitNodePickerNav,
    modifier: Modifier = Modifier,
) {
  val searchTermStr by viewModel.searchTerm.collectAsState()

  if (selectedScope == PortalScope.ExitNodes) {
    ExitNodeWorkspace(
        searchTerm = searchTermStr,
        nav = exitNodePickerNav,
        modifier =
            modifier
                .fillMaxWidth()
                .background(color = MaterialTheme.colorScheme.surface)
                .windowInsetsPadding(WindowInsets.navigationBars),
    )
    return
  }

  LazyColumn(
      modifier =
          modifier
              .fillMaxWidth()
              .background(color = MaterialTheme.colorScheme.surface)
              .windowInsetsPadding(WindowInsets.navigationBars)
  ) {
    when (selectedScope) {
      PortalScope.Machines -> {
        if (peerList.isEmpty()) {
          item(key = "machines_empty") {
            EmptyPortalState(
                stringResource(
                    if (searchTermStr.isNotBlank()) R.string.no_results else R.string.no_machines
                )
            )
          }
        } else {
          machineSections(
              peerList = peerList,
              netmap = netmap,
              expandedPeer = expandedPeer,
              viewModel = viewModel,
              onNavigateToPeerDetails = onNavigateToPeerDetails,
          )
        }
      }
      PortalScope.Services -> {
        if (filteredServices.isEmpty()) {
          item(key = "services_empty") {
            EmptyPortalState(
                stringResource(
                    if (searchTermStr.isNotBlank()) R.string.no_results else R.string.no_services
                )
            )
          }
        } else {
          servicesSection(
              services = filteredServices,
              magicDNSSuffix = magicDNSSuffix,
              viewModel = viewModel,
              leadingDivider = false,
              showHeader = false,
          )
        }
      }
      PortalScope.ExitNodes -> Unit
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
private fun LazyListScope.machineSections(
    peerList: List<PeerSet>,
    netmap: Netmap.NetworkMap?,
    expandedPeer: Tailcfg.Node?,
    viewModel: MainViewModel,
    onNavigateToPeerDetails: (Tailcfg.Node) -> Unit,
) {
  peerList.forEachIndexed { idx, peerSet ->
    if (idx != 0) {
      item(key = "user_divider_${peerSet.id}") { Lists.ItemDivider() }
    }
    if (isAndroidTV()) {
      item { NodesSectionHeader(peerSet = peerSet) }
    } else {
      stickyHeader { NodesSectionHeader(peerSet = peerSet) }
    }
    itemsWithDividers(peerSet.nodes, key = { it.StableID }) { peer ->
      PeerRow(
          peer = peer,
          netmap = netmap,
          expandedPeer = expandedPeer,
          viewModel = viewModel,
          onNavigateToPeerDetails = onNavigateToPeerDetails,
      )
    }
  }
}

@Composable
private fun PeerRow(
    peer: Tailcfg.Node,
    netmap: Netmap.NetworkMap?,
    expandedPeer: Tailcfg.Node?,
    viewModel: MainViewModel,
    onNavigateToPeerDetails: (Tailcfg.Node) -> Unit,
) {
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .defaultMinSize(minHeight = 56.dp)
              .combinedClickable(
                  onClick = { onNavigateToPeerDetails(peer) },
                  onLongClick = { viewModel.expandedMenuPeer.set(peer) },
              )
              .padding(horizontal = 16.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Box(
          modifier =
              Modifier.size(8.dp)
                  .background(
                      color = peer.connectedColor(netmap),
                      shape = RoundedCornerShape(percent = 50),
                  )
      )
      Text(
          text = peer.displayName,
          style = MaterialTheme.typography.titleMedium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
      )
      if (expandedPeer?.StableID == peer.StableID) {
        DeviceDropdownMenu(viewModel, peer, netmap)
      }
    }
    val address = peer.Addresses?.firstOrNull()?.substringBefore('/')
    if (!address.isNullOrBlank()) {
      Text(
          text = address,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(start = 16.dp),
      )
    }
  }
}

@Composable
private fun CompactPortalSearchField(
    query: String,
    onSearch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
  val focusManager = LocalFocusManager.current
  val searchContentDescription = stringResource(R.string.search)
  Box(modifier = modifier.background(color = MaterialTheme.colorScheme.surface)) {
    OutlinedTextField(
        modifier =
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics {
              contentDescription = searchContentDescription
            },
        singleLine = true,
        shape = MaterialTheme.shapes.extraLarge,
        colors = MaterialTheme.colorScheme.searchBarColors,
        leadingIcon = { Icon(imageVector = Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = {
          if (query.isNotEmpty()) {
            IconButton(
                onClick = {
                  focusManager.clearFocus()
                  onSearch("")
                }
            ) {
              Icon(
                  imageVector = Icons.Outlined.Clear,
                  contentDescription = stringResource(R.string.clear_search),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        },
        placeholder = {
          Text(
              text = stringResource(id = R.string.search_ellipsis),
              style = MaterialTheme.typography.bodyMedium,
              maxLines = 1,
          )
        },
        value = query,
        onValueChange = onSearch,
    )
  }
}

@Composable
internal fun EmptyPortalState(text: String) {
  Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

private fun filterServices(
    services: List<ServiceDetails>,
    magicDNSSuffix: String?,
    searchTerm: String,
): List<ServiceDetails> {
  if (searchTerm.isBlank()) return services
  return services.filter { service ->
    listOfNotNull(
            service.label,
            service.shortName,
            service.hostname(magicDNSSuffix),
            service.primaryAddress,
            service.Ports?.joinToString(" "),
            service.actionTypes.joinToString(" "),
        )
        .any { it.contains(searchTerm, ignoreCase = true) }
  }
}

@Composable
fun DeviceDropdownMenu(
    viewModel: MainViewModel,
    peer: Tailcfg.Node,
    netmap: Netmap.NetworkMap?,
) {
  val localClipboardManager = LocalClipboardManager.current
  val context = LocalContext.current
  val favorites by viewModel.favorites.collectAsState()
  val isFavorite = favorites?.isFavoriteDevice(peer.StableID) == true

  DropdownMenu(
      expanded = true,
      onDismissRequest = viewModel::hidePeerDropdownMenu,
  ) {
    netmap?.let { netMap ->
      if (!peer.isSelfNode(netMap)) {
        peer.httpURL()?.let { url ->
          DropdownMenuItem(
              leadingIcon = {
                Icon(painter = painterResource(R.drawable.link), contentDescription = null)
              },
              text = { Text(text = stringResource(R.string.open_in_browser)) },
              onClick = {
                viewModel.hidePeerDropdownMenu()
                openExternalUri(context, url)
              },
          )
        }
        peer.sshTarget()?.let { target ->
          DropdownMenuItem(
              leadingIcon = {
                Icon(painter = painterResource(R.drawable.computer), contentDescription = null)
              },
              text = { Text(text = stringResource(R.string.open_ssh_session)) },
              onClick = {
                viewModel.hidePeerDropdownMenu()
                viewModel.requestSsh(target)
              },
          )
        }
        DropdownMenuItem(
            leadingIcon = {
              Icon(
                  painter = painterResource(R.drawable.sensors_24),
                  contentDescription = null,
              )
            },
            text = { Text(text = stringResource(R.string.ping)) },
            onClick = {
              viewModel.hidePeerDropdownMenu()
              viewModel.startPing(peer)
            },
        )
      }
    }
    DropdownMenuItem(
        leadingIcon = {
          Icon(
              painter = painterResource(R.drawable.clipboard),
              contentDescription = null,
          )
        },
        text = { Text(text = stringResource(R.string.copy_magic_dns_address)) },
        onClick = {
          viewModel.copyMagicDNSAddress(peer, localClipboardManager)
          viewModel.hidePeerDropdownMenu()
        },
    )
    DropdownMenuItem(
        leadingIcon = {
          Icon(
              painter = painterResource(R.drawable.clipboard),
              contentDescription = null,
          )
        },
        text = { Text(text = stringResource(R.string.copy_ipv4_address)) },
        onClick = {
          viewModel.copyIPV4Address(peer, localClipboardManager)
          viewModel.hidePeerDropdownMenu()
        },
    )
    DropdownMenuItem(
        leadingIcon = {
          Icon(
              painter = painterResource(R.drawable.clipboard),
              contentDescription = null,
          )
        },
        text = { Text(text = stringResource(R.string.copy_ipv6_address)) },
        onClick = {
          viewModel.copyIPV6Address(peer, localClipboardManager)
          viewModel.hidePeerDropdownMenu()
        },
    )

    HorizontalDivider()

    DropdownMenuItem(
        leadingIcon = {
          Icon(
              painter = painterResource(if (isFavorite) R.drawable.unpin_24 else R.drawable.pin_24),
              contentDescription = null,
          )
        },
        text = {
          Text(
              text = stringResource(if (isFavorite) R.string.unpin_device else R.string.pin_device)
          )
        },
        onClick = {
          viewModel.togglePin(peer)
          viewModel.hidePeerDropdownMenu()
        },
    )
  }
}

@Composable
fun PeerSet.sectionTitle(): String =
    if (isFavorite) stringResource(id = R.string.pinned_devices)
    else title ?: stringResource(id = R.string.unknown_user)

@Composable
fun NodesSectionHeader(peerSet: PeerSet) {
  Spacer(
      Modifier.height(12.dp).fillMaxWidth().background(color = MaterialTheme.colorScheme.surface)
  )
  Lists.LargeTitle(
      peerSet.sectionTitle(),
      bottomPadding = 6.dp,
      focusable = isAndroidTV(),
      style = MaterialTheme.typography.titleMedium,
      fontWeight = FontWeight.SemiBold,
      leadingIcon =
          if (peerSet.isFavorite) {
            {
              Icon(
                  painter = painterResource(R.drawable.pin_24),
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          } else null,
  )
}

@Preview(showBackground = true)
@Composable
private fun NodesSectionHeaderPreview() {
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    NodesSectionHeader(peerSet = PeerSet(FAVORITES_ID, null, nodes = emptyList()))
    NodesSectionHeader(peerSet = PeerSet(1, "Thing", nodes = emptyList()))
  }
}

@Composable
fun ExpiryNotification(netmap: Netmap.NetworkMap, action: () -> Unit = {}) {
  Box(modifier = Modifier.background(color = MaterialTheme.colorScheme.surfaceContainer)) {
    Box(
        modifier =
            Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
                .clip(shape = RoundedCornerShape(10.dp, 10.dp, 10.dp, 10.dp))
                .fillMaxWidth()
    ) {
      ListItem(
          modifier = Modifier.clickable { action() },
          colors = MaterialTheme.colorScheme.warningListItem,
          headlineContent = {
            Text(
                netmap.SelfNode.expiryLabel(),
                style = MaterialTheme.typography.titleMedium,
            )
          },
          supportingContent = {
            Text(
                stringResource(id = R.string.keyExpiryExplainer),
                style = MaterialTheme.typography.bodyMedium,
            )
          },
      )
    }
  }
}

@Composable
fun PromptForMissingPermissions(viewModel: MainViewModel) {
  if (viewModel.skipPromptsForAuthKeyLogin()) {
    return
  }
  Permissions.prompt.forEach { (permission, requestPermissions) ->
    ErrorDialog(
        title = permission.title,
        message = permission.description,
        buttonText = R.string._continue,
    ) {
      requestPermissions()
    }
  }
}

@Composable
fun Search(
    onSearchBarClick: () -> Unit, // Callback for navigating to SearchView
    backgroundColor: Color = MaterialTheme.colorScheme.background, // Default background color
) {
  // Prevent multiple taps
  var isNavigating by remember { mutableStateOf(false) }
  Box(
      modifier =
          Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(top = 8.dp)
  ) {
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp)
                .height(56.dp)
                .clip(MaterialTheme.shapes.extraLarge) // Rounded corners for search bar
                .background(backgroundColor) // Search bar background
                .clickable(enabled = !isNavigating) { // Intercept taps
                  isNavigating = true
                  onSearchBarClick()
                }
                .padding(horizontal = 16.dp) // Internal padding
    ) {
      Row(
          verticalAlignment = Alignment.CenterVertically, // Ensure icon aligns with text
          modifier = Modifier.fillMaxSize(),
      ) {
        // Leading Icon
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = "Search",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 0.dp), // Optional start padding for alignment
        )
        Spacer(modifier = Modifier.width(4.dp))
        // Placeholder Text
        Text(
            text = stringResource(R.string.search_ellipsis),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f), // Ensure text takes up remaining space
        )
      }
    }
  }
}

@Preview
@Composable
fun MainViewPreview() {
  val fakePrompt = emptyFlow<Unit>()
  val appViewModel = AppViewModel(App.get(), fakePrompt)
  val vm = MainViewModel(appViewModel)
  MainView(
      {},
      MainViewNavigation(
          onNavigateToSettings = {},
          onNavigateToPeerDetails = {},
          onNavigateToExitNodes = {},
          onNavigateToHealth = {},
          exitNodePickerNav =
              ExitNodePickerNav(
                  onNavigateBackHome = {},
                  onNavigateBackToExitNodes = {},
                  onNavigateToMullvad = {},
                  onNavigateToMullvadInfo = {},
                  onNavigateBackToMullvad = {},
                  onNavigateToMullvadCountry = {},
                  onNavigateToRunAsExitNode = {},
              ),
      ),
      vm,
  )
}
