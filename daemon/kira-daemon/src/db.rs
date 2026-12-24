use crate::crypto::{now_unix_millis, SealedSecret};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use std::path::Path;
use thiserror::Error;
use tokio::sync::{broadcast, mpsc, oneshot};

#[derive(Debug, Error)]
pub enum DbError {
    #[error("SQLite error: {0}")]
    Sqlite(#[from] rusqlite::Error),
    #[error("database actor channel closed")]
    Closed,
    #[error("not found: {0}")]
    NotFound(String),
    #[error("invalid state transition: {0}")]
    InvalidTransition(String),
    #[error("encryption key error: {0}")]
    Encryption(String),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairedDevice {
    pub device_id: String,
    pub label: String,
    pub pubkey_hex: String,
    pub paired_at: i64,
    pub last_seen_at: Option<i64>,
    pub revoked: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultGrantRow {
    pub grant_id: String,
    pub scope: String,
    pub label: String,
    pub provider_or_server: String,
    pub nonce_hex: String,
    pub ciphertext_b64: String,
    pub expires_at: Option<i64>,
    pub created_at: i64,
    pub revoked: bool,
}

impl VaultGrantRow {
    pub fn sealed(&self) -> SealedSecret {
        SealedSecret {
            nonce_hex: self.nonce_hex.clone(),
            ciphertext_b64: self.ciphertext_b64.clone(),
        }
        DbCommand::FailOrphanedRunningTurns { reply } => {
            let now = now_unix_millis();
            let res = conn
                .execute(
                    "UPDATE daemon_turns
                     SET status = 'failed',
                         finished_at = COALESCE(finished_at, ?1),
                         error_text = COALESCE(error_text, 'daemon restarted while turn was running')
                     WHERE status = 'running'",
                    params![now],
                )
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultGrantSummary {
    pub grant_id: String,
    pub scope: String,
    pub label: String,
    pub provider_or_server: String,
    pub expires_at: Option<i64>,
    pub created_at: i64,
    pub revoked: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RoutineRow {
    pub routine_id: String,
    pub space_id: String,
    #[serde(default)]
    pub origin_chat_id: Option<String>,
    pub name: String,
    pub cron_expr: String,
    pub timezone: String,
    pub missed_policy: String, // "coalesce_latest" | "skip_stale"
    pub steps_json: String,
    pub enabled: bool,
    pub updated_at: i64,
    #[serde(default)]
    pub last_run_at: Option<i64>,
    #[serde(default)]
    pub last_status: Option<String>,
    #[serde(default)]
    pub last_error: Option<String>,
    /// `"action_or_error"` | `"every_run"` | `"errors_only"`
    #[serde(default = "default_routine_notify_policy")]
    pub notify_policy: String,
    #[serde(default)]
    pub run_count: i64,
    #[serde(default)]
    pub noop_count: i64,
    #[serde(default)]
    pub action_count: i64,
    #[serde(default)]
    pub last_noop_at: Option<i64>,
    #[serde(default)]
    pub last_noop_summary: Option<String>,
    #[serde(default)]
    pub last_action_at: Option<i64>,
    #[serde(default)]
    pub last_action_summary: Option<String>,
    #[serde(default)]
    pub last_output_summary: Option<String>,
}

pub fn default_routine_notify_policy() -> String {
    "every_run".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ScheduledOccurrenceRow {
    pub occurrence_id: String,
    pub routine_id: String,
    pub scheduled_for_ms: i64,
    pub status: String, // "pending" | "running" | "awaiting_approval" | "completed" | "failed" | "skipped_coalesced" | "skipped_stale"
    pub started_at: Option<i64>,
    pub finished_at: Option<i64>,
    pub last_error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RoutineCheckpointRow {
    pub occurrence_id: String,
    pub step_index: i64,
    pub output_text: String,
    pub tainted: bool,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DaemonEventRecord {
    pub seq: i64,
    pub kind: String,
    pub run_id: Option<String>,
    pub chat_id: Option<String>,
    pub payload_json: String,
    pub created_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DaemonEffectRow {
    pub effect_id: String,
    pub occurrence_id: Option<String>,
    pub kind: String,
    pub target: String,
    pub payload_json: String,
    pub expected_tool_digest: Option<String>,
    pub status: String, // "pending_approval" | "approved" | "denied" | "dispatching" | "succeeded" | "failed" | "outcome_unknown"
    pub decision_by: Option<String>,
    pub decision_sig_hex: Option<String>,
    pub result_json: Option<String>,
    pub last_error: Option<String>,
    pub created_at: i64,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HostedMcpServerRow {
    pub server_id: String,
    pub label: String,
    pub transport: String, // "stdio" | "http"
    pub command: String,
    pub args_json: String,
    pub cwd: String,
    pub env_grant_id: Option<String>,
    pub remote_url: Option<String>,
    pub enabled: bool,
    pub consecutive_failures: i64,
    pub circuit_open: bool,
    pub created_at: i64,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChatSyncEventRow {
    #[serde(default)]
    pub cursor: i64,
    pub space_id: String,
    pub chat_id: String,
    pub message_id: String,
    #[serde(default)]
    pub client_msg_id: Option<String>,
    pub role: String,
    pub text: String,
    pub state: String,
    #[serde(default)]
    pub parent_id: Option<String>,
    #[serde(default)]
    pub model_id: Option<String>,
    #[serde(default)]
    pub provider_label: Option<String>,
    #[serde(default)]
    pub turn_id: Option<String>,
    #[serde(default)]
    pub created_at: i64,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub usage_json: Option<String>,
    #[serde(default)]
    pub steps: Option<i64>,
    #[serde(default)]
    pub tool_events_json: Option<String>,
    #[serde(default)]
    pub paused_reason: Option<String>,
    #[serde(default)]
    pub can_continue: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DaemonTurnRow {
    pub turn_id: String,
    pub space_id: String,
    pub chat_id: String,
    pub trigger_msg_id: Option<String>,
    pub assistant_msg_id: String,
    pub status: String, // "running" | "completed" | "failed" | "cancelled"
    pub model_id: String,
    pub dialect: String,
    pub started_at: i64,
    pub finished_at: Option<i64>,
    pub reply_text: String,
    pub thinking_text: String,
    pub tool_events_json: String,
    pub error_text: Option<String>,
    pub ephemeral: bool,
    pub notify_policy: String,
    pub notify_threshold_secs: i64,
    #[serde(default)]
    pub usage_json: String,
    #[serde(default = "default_turn_steps")]
    pub steps: i64,
    #[serde(default)]
    pub paused_reason: Option<String>,
    #[serde(default)]
    pub can_continue: bool,
}

fn default_turn_steps() -> i64 {
    1
}

enum DbCommand {
    UpsertMeta {
        key: String,
        value: String,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    GetMeta {
        key: String,
        reply: oneshot::Sender<Result<Option<String>, DbError>>,
    },
    DeleteMeta {
        key: String,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    UpsertPairedDevice {
        device: PairedDevice,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    GetPairedDevice {
        device_id: String,
        reply: oneshot::Sender<Result<Option<PairedDevice>, DbError>>,
    },
    TouchPairedDevice {
        device_id: String,
        at_ms: i64,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    ListPairedDevices {
        reply: oneshot::Sender<Result<Vec<PairedDevice>, DbError>>,
    },
    UpsertVaultGrant {
        grant: VaultGrantRow,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    GetVaultGrant {
        grant_id: String,
        reply: oneshot::Sender<Result<Option<VaultGrantRow>, DbError>>,
    },
    FindActiveVaultGrant {
        scope: String,
        provider_or_server: String,
        now_ms: i64,
        reply: oneshot::Sender<Result<Option<VaultGrantRow>, DbError>>,
    },
    ListVaultGrantSummaries {
        reply: oneshot::Sender<Result<Vec<VaultGrantSummary>, DbError>>,
    },
    RevokeVaultGrant {
        grant_id: String,
        reply: oneshot::Sender<Result<bool, DbError>>,
    },
    UpsertRoutine {
        routine: RoutineRow,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    RecordRoutineRun {
        routine_id: String,
        last_run_at: i64,
        last_status: String,
        last_error: Option<String>,
        updated_at: i64,
        is_noop: bool,
        is_action: bool,
        summary: Option<String>,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    SetRoutineEnabled {
        routine_id: String,
        enabled: bool,
        updated_at: i64,
        reply: oneshot::Sender<Result<bool, DbError>>,
    },
    SetRoutineNotifyPolicy {
        routine_id: String,
        notify_policy: String,
        updated_at: i64,
        reply: oneshot::Sender<Result<bool, DbError>>,
    },
    ListRoutines {
        only_enabled: bool,
        reply: oneshot::Sender<Result<Vec<RoutineRow>, DbError>>,
    },
    DeleteRoutine {
        routine_id: String,
        reply: oneshot::Sender<Result<bool, DbError>>,
    },
    EnsureOccurrence {
        occ: ScheduledOccurrenceRow,
        reply: oneshot::Sender<Result<bool, DbError>>,
    },
    UpdateOccurrenceStatus {
        occurrence_id: String,
        status: String,
        started_at: Option<i64>,
        finished_at: Option<i64>,
        last_error: Option<String>,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    ListOccurrencesForRoutine {
        routine_id: String,
        limit: i64,
        reply: oneshot::Sender<Result<Vec<ScheduledOccurrenceRow>, DbError>>,
    },
    LastScheduledForRoutine {
        routine_id: String,
        reply: oneshot::Sender<Result<Option<i64>, DbError>>,
    },
    UpsertCheckpoint {
        checkpoint: RoutineCheckpointRow,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    ListCheckpoints {
        occurrence_id: String,
        reply: oneshot::Sender<Result<Vec<RoutineCheckpointRow>, DbError>>,
    },
    AppendEvent {
        kind: String,
        run_id: Option<String>,
        chat_id: Option<String>,
        payload_json: String,
        reply: oneshot::Sender<Result<DaemonEventRecord, DbError>>,
    },
    PollEvents {
        after_seq: i64,
        limit: i64,
        reply: oneshot::Sender<Result<Vec<DaemonEventRecord>, DbError>>,
    },
    CreateEffect {
        effect: DaemonEffectRow,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    GetEffect {
        effect_id: String,
        reply: oneshot::Sender<Result<Option<DaemonEffectRow>, DbError>>,
    },
    ListEffects {
        status_filter: Option<String>,
        reply: oneshot::Sender<Result<Vec<DaemonEffectRow>, DbError>>,
    },
    DecideEffect {
        effect_id: String,
        approved: bool,
        decision_by: String,
        decision_sig_hex: String,
        reply: oneshot::Sender<Result<DaemonEffectRow, DbError>>,
    },
    /// TX5: Atomically transitions `approved -> dispatching` with `PRAGMA synchronous = FULL` commit
    /// BEFORE any external side effect is dispatched.
    BeginEffectDispatchTx5 {
        effect_id: String,
        reply: oneshot::Sender<Result<DaemonEffectRow, DbError>>,
    },
    CompleteEffect {
        effect_id: String,
        status: String,
        result_json: Option<String>,
        last_error: Option<String>,
        reply: oneshot::Sender<Result<DaemonEffectRow, DbError>>,
    },
    RecoverInFlightEffects {
        reply: oneshot::Sender<Result<Vec<String>, DbError>>,
    },
    UpsertMcpServer {
        server: HostedMcpServerRow,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    GetMcpServer {
        server_id: String,
        reply: oneshot::Sender<Result<Option<HostedMcpServerRow>, DbError>>,
    },
    ListMcpServers {
        reply: oneshot::Sender<Result<Vec<HostedMcpServerRow>, DbError>>,
    },
    DeleteMcpServer {
        server_id: String,
        reply: oneshot::Sender<Result<bool, DbError>>,
    },
    RecordMcpOutcome {
        server_id: String,
        success: bool,
        threshold: i64,
        reply: oneshot::Sender<Result<HostedMcpServerRow, DbError>>,
    },
    ResetMcpCircuit {
        server_id: String,
        reply: oneshot::Sender<Result<bool, DbError>>,
    },
    ListSyncPeers {
        hub_id: String,
        reply: oneshot::Sender<Result<Vec<String>, DbError>>,
    },
    ListSyncBatches {
        hub_id: String,
        device_dir: String,
        after_file: Option<String>,
        reply: oneshot::Sender<Result<Vec<String>, DbError>>,
    },
    PutSyncBatch {
        hub_id: String,
        device_dir: String,
        file_name: String,
        envelope_b64: String,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    GetSyncBatch {
        hub_id: String,
        device_dir: String,
        file_name: String,
        reply: oneshot::Sender<Result<Option<String>, DbError>>,
    },
    UpsertChatSyncEvent {
        event: ChatSyncEventRow,
        reply: oneshot::Sender<Result<i64, DbError>>,
    },
    PullChatSyncEvents {
        after_cursor: i64,
        chat_id: Option<String>,
        limit: i64,
        reply: oneshot::Sender<Result<Vec<ChatSyncEventRow>, DbError>>,
    },
    PurgeChatSyncData {
        turn_id: Option<String>,
        chat_id: Option<String>,
        message_id: Option<String>,
        reply: oneshot::Sender<Result<usize, DbError>>,
    },
    UpsertDaemonTurn {
        turn: DaemonTurnRow,
        reply: oneshot::Sender<Result<(), DbError>>,
    },
    GetDaemonTurn {
        turn_id: String,
        reply: oneshot::Sender<Result<Option<DaemonTurnRow>, DbError>>,
    },
    FailOrphanedRunningTurns {
        reply: oneshot::Sender<Result<usize, DbError>>,
    },
}

/// Async handle to the single-writer SQLite actor.
#[derive(Clone)]
pub struct DaemonDb {
    tx: mpsc::Sender<DbCommand>,
    event_tx: broadcast::Sender<DaemonEventRecord>,
}

impl DaemonDb {
    pub fn open_file(path: &Path, db_encryption_key_hex: Option<&str>) -> Result<Self, DbError> {
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let conn = Connection::open(path)?;
        Self::from_connection(conn, db_encryption_key_hex)
    }

    pub fn open_in_memory() -> Result<Self, DbError> {
        let conn = Connection::open_in_memory()?;
        Self::from_connection(conn, None)
    }

    fn from_connection(
        conn: Connection,
        db_encryption_key_hex: Option<&str>,
    ) -> Result<Self, DbError> {
        configure_and_migrate(&conn, db_encryption_key_hex)?;

        let (tx, mut rx) = mpsc::channel::<DbCommand>(256);
        let (event_tx, _) = broadcast::channel::<DaemonEventRecord>(256);
        let event_tx_actor = event_tx.clone();

        std::thread::Builder::new()
            .name("kira-daemon-sqlite-writer".to_string())
            .spawn(move || {
                while let Some(cmd) = rx.blocking_recv() {
                    handle_command(&conn, &event_tx_actor, cmd);
                }
            })
            .map_err(|e| DbError::Encryption(format!("spawn db thread: {e}")))?;

        Ok(Self { tx, event_tx })
    }

    pub fn subscribe_events(&self) -> broadcast::Receiver<DaemonEventRecord> {
        self.event_tx.subscribe()
    }

    async fn call<T>(
        &self,
        make: impl FnOnce(oneshot::Sender<Result<T, DbError>>) -> DbCommand,
    ) -> Result<T, DbError> {
        let (reply_tx, reply_rx) = oneshot::channel();
        self.tx.send(make(reply_tx)).await.map_err(|_| DbError::Closed)?;
        reply_rx.await.map_err(|_| DbError::Closed)?
    }

    pub async fn upsert_meta(&self, key: String, value: String) -> Result<(), DbError> {
        self.call(|reply| DbCommand::UpsertMeta { key, value, reply })
            .await
    }

    pub async fn get_meta(&self, key: String) -> Result<Option<String>, DbError> {
        self.call(|reply| DbCommand::GetMeta { key, reply }).await
    }

    pub async fn delete_meta(&self, key: String) -> Result<(), DbError> {
        self.call(|reply| DbCommand::DeleteMeta { key, reply })
            .await
    }

    pub async fn fail_orphaned_running_turns(&self) -> Result<usize, DbError> {
        self.call(|reply| DbCommand::FailOrphanedRunningTurns { reply })
            .await
    }

    pub async fn upsert_paired_device(&self, device: PairedDevice) -> Result<(), DbError> {
        self.call(|reply| DbCommand::UpsertPairedDevice { device, reply })
            .await
    }

    pub async fn get_paired_device(&self, device_id: String) -> Result<Option<PairedDevice>, DbError> {
        self.call(|reply| DbCommand::GetPairedDevice { device_id, reply })
            .await
    }

    pub async fn touch_paired_device(&self, device_id: String, at_ms: i64) -> Result<(), DbError> {
        self.call(|reply| DbCommand::TouchPairedDevice {
            device_id,
            at_ms,
            reply,
        })
        .await
    }

    pub async fn list_paired_devices(&self) -> Result<Vec<PairedDevice>, DbError> {
        self.call(|reply| DbCommand::ListPairedDevices { reply }).await
    }

    pub async fn upsert_vault_grant(&self, grant: VaultGrantRow) -> Result<(), DbError> {
        self.call(|reply| DbCommand::UpsertVaultGrant { grant, reply })
            .await
    }

    pub async fn get_vault_grant(&self, grant_id: String) -> Result<Option<VaultGrantRow>, DbError> {
        self.call(|reply| DbCommand::GetVaultGrant { grant_id, reply })
            .await
    }

    pub async fn find_active_vault_grant(
        &self,
        scope: String,
        provider_or_server: String,
        now_ms: i64,
    ) -> Result<Option<VaultGrantRow>, DbError> {
        self.call(|reply| DbCommand::FindActiveVaultGrant {
            scope,
            provider_or_server,
            now_ms,
            reply,
        })
        .await
    }

    pub async fn list_vault_grant_summaries(&self) -> Result<Vec<VaultGrantSummary>, DbError> {
        self.call(|reply| DbCommand::ListVaultGrantSummaries { reply })
            .await
    }

    pub async fn revoke_vault_grant(&self, grant_id: String) -> Result<bool, DbError> {
        self.call(|reply| DbCommand::RevokeVaultGrant { grant_id, reply })
            .await
    }

    pub async fn upsert_routine(&self, routine: RoutineRow) -> Result<(), DbError> {
        self.call(|reply| DbCommand::UpsertRoutine { routine, reply })
            .await
    }

    pub async fn record_routine_run(
        &self,
        routine_id: String,
        last_run_at: i64,
        last_status: String,
        last_error: Option<String>,
        updated_at: i64,
    ) -> Result<(), DbError> {
        self.record_routine_run_detailed(
            routine_id,
            last_run_at,
            last_status,
            last_error,
            updated_at,
            false,
            false,
            None,
        )
        .await
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn record_routine_run_detailed(
        &self,
        routine_id: String,
        last_run_at: i64,
        last_status: String,
        last_error: Option<String>,
        updated_at: i64,
        is_noop: bool,
        is_action: bool,
        summary: Option<String>,
    ) -> Result<(), DbError> {
        self.call(|reply| DbCommand::RecordRoutineRun {
            routine_id,
            last_run_at,
            last_status,
            last_error,
            updated_at,
            is_noop,
            is_action,
            summary,
            reply,
        })
        .await
    }

    pub async fn set_routine_enabled(
        &self,
        routine_id: String,
        enabled: bool,
        updated_at: i64,
    ) -> Result<bool, DbError> {
        self.call(|reply| DbCommand::SetRoutineEnabled {
            routine_id,
            enabled,
            updated_at,
            reply,
        })
        .await
    }

    pub async fn set_routine_notify_policy(
        &self,
        routine_id: String,
        notify_policy: String,
        updated_at: i64,
    ) -> Result<bool, DbError> {
        self.call(|reply| DbCommand::SetRoutineNotifyPolicy {
            routine_id,
            notify_policy,
            updated_at,
            reply,
        })
        .await
    }

    pub async fn list_routines(&self, only_enabled: bool) -> Result<Vec<RoutineRow>, DbError> {
        self.call(|reply| DbCommand::ListRoutines {
            only_enabled,
            reply,
        })
        .await
    }

    pub async fn delete_routine(&self, routine_id: String) -> Result<bool, DbError> {
        self.call(|reply| DbCommand::DeleteRoutine { routine_id, reply })
            .await
    }

    pub async fn ensure_occurrence(&self, occ: ScheduledOccurrenceRow) -> Result<bool, DbError> {
        self.call(|reply| DbCommand::EnsureOccurrence { occ, reply })
            .await
    }

    pub async fn update_occurrence_status(
        &self,
        occurrence_id: String,
        status: String,
        started_at: Option<i64>,
        finished_at: Option<i64>,
        last_error: Option<String>,
    ) -> Result<(), DbError> {
        self.call(|reply| DbCommand::UpdateOccurrenceStatus {
            occurrence_id,
            status,
            started_at,
            finished_at,
            last_error,
            reply,
        })
        .await
    }

    pub async fn list_occurrences_for_routine(
        &self,
        routine_id: String,
        limit: i64,
    ) -> Result<Vec<ScheduledOccurrenceRow>, DbError> {
        self.call(|reply| DbCommand::ListOccurrencesForRoutine {
            routine_id,
            limit,
            reply,
        })
        .await
    }

    pub async fn last_scheduled_for_routine(
        &self,
        routine_id: String,
    ) -> Result<Option<i64>, DbError> {
        self.call(|reply| DbCommand::LastScheduledForRoutine { routine_id, reply })
            .await
    }

    pub async fn upsert_checkpoint(&self, checkpoint: RoutineCheckpointRow) -> Result<(), DbError> {
        self.call(|reply| DbCommand::UpsertCheckpoint { checkpoint, reply })
            .await
    }

    pub async fn list_checkpoints(
        &self,
        occurrence_id: String,
    ) -> Result<Vec<RoutineCheckpointRow>, DbError> {
        self.call(|reply| DbCommand::ListCheckpoints {
            occurrence_id,
            reply,
        })
        .await
    }

    pub async fn append_event(
        &self,
        kind: impl Into<String>,
        run_id: Option<String>,
        chat_id: Option<String>,
        payload_json: String,
    ) -> Result<DaemonEventRecord, DbError> {
        self.call(|reply| DbCommand::AppendEvent {
            kind: kind.into(),
            run_id,
            chat_id,
            payload_json,
            reply,
        })
        .await
    }

    pub async fn poll_events(
        &self,
        after_seq: i64,
        limit: i64,
    ) -> Result<Vec<DaemonEventRecord>, DbError> {
        self.call(|reply| DbCommand::PollEvents {
            after_seq,
            limit,
            reply,
        })
        .await
    }

    pub async fn create_effect(&self, effect: DaemonEffectRow) -> Result<(), DbError> {
        self.call(|reply| DbCommand::CreateEffect { effect, reply })
            .await
    }

    pub async fn get_effect(&self, effect_id: String) -> Result<Option<DaemonEffectRow>, DbError> {
        self.call(|reply| DbCommand::GetEffect { effect_id, reply })
            .await
    }

    pub async fn list_effects(
        &self,
        status_filter: Option<String>,
    ) -> Result<Vec<DaemonEffectRow>, DbError> {
        self.call(|reply| DbCommand::ListEffects {
            status_filter,
            reply,
        })
        .await
    }

    pub async fn decide_effect(
        &self,
        effect_id: String,
        approved: bool,
        decision_by: String,
        decision_sig_hex: String,
    ) -> Result<DaemonEffectRow, DbError> {
        self.call(|reply| DbCommand::DecideEffect {
            effect_id,
            approved,
            decision_by,
            decision_sig_hex,
            reply,
        })
        .await
    }

    pub async fn begin_effect_dispatch_tx5(
        &self,
        effect_id: String,
    ) -> Result<DaemonEffectRow, DbError> {
        self.call(|reply| DbCommand::BeginEffectDispatchTx5 { effect_id, reply })
            .await
    }

    pub async fn complete_effect(
        &self,
        effect_id: String,
        status: String,
        result_json: Option<String>,
        last_error: Option<String>,
    ) -> Result<DaemonEffectRow, DbError> {
        self.call(|reply| DbCommand::CompleteEffect {
            effect_id,
            status,
            result_json,
            last_error,
            reply,
        })
        .await
    }

    pub async fn recover_in_flight_effects(&self) -> Result<Vec<String>, DbError> {
        self.call(|reply| DbCommand::RecoverInFlightEffects { reply })
            .await
    }

    pub async fn upsert_mcp_server(&self, server: HostedMcpServerRow) -> Result<(), DbError> {
        self.call(|reply| DbCommand::UpsertMcpServer { server, reply })
            .await
    }

    pub async fn get_mcp_server(
        &self,
        server_id: String,
    ) -> Result<Option<HostedMcpServerRow>, DbError> {
        self.call(|reply| DbCommand::GetMcpServer { server_id, reply })
            .await
    }

    pub async fn list_mcp_servers(&self) -> Result<Vec<HostedMcpServerRow>, DbError> {
        self.call(|reply| DbCommand::ListMcpServers { reply }).await
    }

    pub async fn delete_mcp_server(&self, server_id: String) -> Result<bool, DbError> {
        self.call(|reply| DbCommand::DeleteMcpServer { server_id, reply })
            .await
    }

    pub async fn record_mcp_outcome(
        &self,
        server_id: String,
        success: bool,
        threshold: i64,
    ) -> Result<HostedMcpServerRow, DbError> {
        self.call(|reply| DbCommand::RecordMcpOutcome {
            server_id,
            success,
            threshold,
            reply,
        })
        .await
    }

    pub async fn reset_mcp_circuit(&self, server_id: String) -> Result<bool, DbError> {
        self.call(|reply| DbCommand::ResetMcpCircuit { server_id, reply })
            .await
    }

    pub async fn list_sync_peers(&self, hub_id: String) -> Result<Vec<String>, DbError> {
        self.call(|reply| DbCommand::ListSyncPeers { hub_id, reply })
            .await
    }

    pub async fn list_sync_batches(
        &self,
        hub_id: String,
        device_dir: String,
        after_file: Option<String>,
    ) -> Result<Vec<String>, DbError> {
        self.call(|reply| DbCommand::ListSyncBatches {
            hub_id,
            device_dir,
            after_file,
            reply,
        })
        .await
    }

    pub async fn put_sync_batch(
        &self,
        hub_id: String,
        device_dir: String,
        file_name: String,
        envelope_b64: String,
    ) -> Result<(), DbError> {
        self.call(|reply| DbCommand::PutSyncBatch {
            hub_id,
            device_dir,
            file_name,
            envelope_b64,
            reply,
        })
        .await
    }

    pub async fn get_sync_batch(
        &self,
        hub_id: String,
        device_dir: String,
        file_name: String,
    ) -> Result<Option<String>, DbError> {
        self.call(|reply| DbCommand::GetSyncBatch {
            hub_id,
            device_dir,
            file_name,
            reply,
        })
        .await
    }

    pub async fn upsert_chat_sync_event(&self, event: ChatSyncEventRow) -> Result<i64, DbError> {
        self.call(|reply| DbCommand::UpsertChatSyncEvent { event, reply })
            .await
    }

    pub async fn pull_chat_sync_events(
        &self,
        after_cursor: i64,
        chat_id: Option<String>,
        limit: i64,
    ) -> Result<Vec<ChatSyncEventRow>, DbError> {
        self.call(|reply| DbCommand::PullChatSyncEvents {
            after_cursor,
            chat_id,
            limit,
            reply,
        })
        .await
    }

    pub async fn purge_chat_sync_data(
        &self,
        turn_id: Option<String>,
        chat_id: Option<String>,
        message_id: Option<String>,
    ) -> Result<usize, DbError> {
        self.call(|reply| DbCommand::PurgeChatSyncData {
            turn_id,
            chat_id,
            message_id,
            reply,
        })
        .await
    }

    pub async fn upsert_daemon_turn(&self, turn: DaemonTurnRow) -> Result<(), DbError> {
        self.call(|reply| DbCommand::UpsertDaemonTurn { turn, reply })
            .await
    }

    pub async fn get_daemon_turn(&self, turn_id: String) -> Result<Option<DaemonTurnRow>, DbError> {
        self.call(|reply| DbCommand::GetDaemonTurn { turn_id, reply })
            .await
        DbCommand::FailOrphanedRunningTurns { reply } => {
            let now = now_unix_millis();
            let res = conn
                .execute(
                    "UPDATE daemon_turns
                     SET status = 'failed',
                         finished_at = COALESCE(finished_at, ?1),
                         error_text = COALESCE(error_text, 'daemon restarted while turn was running')
                     WHERE status = 'running'",
                    params![now],
                )
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
    }
}

fn configure_and_migrate(
    conn: &Connection,
    db_encryption_key_hex: Option<&str>,
) -> Result<(), DbError> {
    if let Some(key_hex) = db_encryption_key_hex {
        let trimmed = key_hex.trim();
        if !trimmed.is_empty() {
            if trimmed.len() != 64 || !trimmed.bytes().all(|b| b.is_ascii_hexdigit()) {
                return Err(DbError::Encryption(
                    "db encryption key must be 64 hex chars (32 bytes)".into(),
                ));
            }
            // Compatible with both SQLite3 Multiple Ciphers (`sqlite3mc`) and SQLCipher (zero OpenSSL).
            let pragma = format!("PRAGMA key = \"x'{trimmed}'\";");
            conn.execute_batch(&pragma)?;
            // Verify readability immediately so a wrong key fails closed.
            let _: i64 = conn
                .query_row("SELECT count(*) FROM sqlite_master", [], |r| r.get(0))
                .map_err(|e| DbError::Encryption(format!("database key verification failed: {e}")))?;
        }
    }

    conn.execute_batch(
        "PRAGMA journal_mode = WAL;
         PRAGMA synchronous = FULL;
         PRAGMA temp_store = MEMORY;
         PRAGMA foreign_keys = ON;
         PRAGMA busy_timeout = 5000;",
    )?;

    conn.execute_batch(
        "CREATE TABLE IF NOT EXISTS daemon_meta (
            key TEXT PRIMARY KEY NOT NULL,
            value TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS paired_devices (
            device_id TEXT PRIMARY KEY NOT NULL,
            label TEXT NOT NULL,
            pubkey_hex TEXT NOT NULL UNIQUE,
            paired_at INTEGER NOT NULL,
            last_seen_at INTEGER,
            revoked INTEGER NOT NULL DEFAULT 0
        );

        CREATE TABLE IF NOT EXISTS daemon_vault (
            grant_id TEXT PRIMARY KEY NOT NULL,
            scope TEXT NOT NULL,
            label TEXT NOT NULL,
            provider_or_server TEXT NOT NULL,
            nonce_hex TEXT NOT NULL,
            ciphertext_b64 TEXT NOT NULL,
            expires_at INTEGER,
            created_at INTEGER NOT NULL,
            revoked INTEGER NOT NULL DEFAULT 0
        );
        CREATE INDEX IF NOT EXISTS idx_daemon_vault_lookup
            ON daemon_vault(scope, provider_or_server, revoked);

        CREATE TABLE IF NOT EXISTS routines (
            routine_id TEXT PRIMARY KEY NOT NULL,
            space_id TEXT NOT NULL,
            origin_chat_id TEXT,
            name TEXT NOT NULL,
            cron_expr TEXT NOT NULL,
            timezone TEXT NOT NULL DEFAULT 'UTC',
            missed_policy TEXT NOT NULL DEFAULT 'coalesce_latest',
            steps_json TEXT NOT NULL,
            enabled INTEGER NOT NULL DEFAULT 1,
            updated_at INTEGER NOT NULL,
            last_run_at INTEGER,
            last_status TEXT,
            last_error TEXT
        );

        CREATE TABLE IF NOT EXISTS scheduled_occurrence (
            occurrence_id TEXT PRIMARY KEY NOT NULL,
            routine_id TEXT NOT NULL REFERENCES routines(routine_id) ON DELETE CASCADE,
            scheduled_for_ms INTEGER NOT NULL,
            status TEXT NOT NULL,
            started_at INTEGER,
            finished_at INTEGER,
            last_error TEXT,
            UNIQUE(routine_id, scheduled_for_ms)
        );
        CREATE INDEX IF NOT EXISTS idx_occ_routine_time
            ON scheduled_occurrence(routine_id, scheduled_for_ms DESC);

        CREATE TABLE IF NOT EXISTS routine_checkpoint (
            occurrence_id TEXT NOT NULL REFERENCES scheduled_occurrence(occurrence_id) ON DELETE CASCADE,
            step_index INTEGER NOT NULL,
            output_text TEXT NOT NULL,
            tainted INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL,
            PRIMARY KEY(occurrence_id, step_index)
        );

        CREATE TABLE IF NOT EXISTS daemon_event_log (
            seq INTEGER PRIMARY KEY AUTOINCREMENT,
            kind TEXT NOT NULL,
            run_id TEXT,
            chat_id TEXT,
            payload_json TEXT NOT NULL,
            created_at INTEGER NOT NULL
        );

        CREATE TABLE IF NOT EXISTS daemon_effects (
            effect_id TEXT PRIMARY KEY NOT NULL,
            occurrence_id TEXT,
            kind TEXT NOT NULL,
            target TEXT NOT NULL,
            payload_json TEXT NOT NULL,
            expected_tool_digest TEXT,
            status TEXT NOT NULL,
            decision_by TEXT,
            decision_sig_hex TEXT,
            result_json TEXT,
            last_error TEXT,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_effects_status ON daemon_effects(status);

        CREATE TABLE IF NOT EXISTS hosted_mcp_servers (
            server_id TEXT PRIMARY KEY NOT NULL,
            label TEXT NOT NULL,
            transport TEXT NOT NULL,
            command TEXT NOT NULL,
            args_json TEXT NOT NULL DEFAULT '[]',
            cwd TEXT NOT NULL DEFAULT '.',
            env_grant_id TEXT,
            remote_url TEXT,
            enabled INTEGER NOT NULL DEFAULT 1,
            consecutive_failures INTEGER NOT NULL DEFAULT 0,
            circuit_open INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        );

        CREATE TABLE IF NOT EXISTS sync_batches (
            hub_id TEXT NOT NULL,
            device_dir TEXT NOT NULL,
            file_name TEXT NOT NULL,
            envelope_b64 TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            PRIMARY KEY (hub_id, device_dir, file_name)
        );
        CREATE INDEX IF NOT EXISTS idx_sync_batches_hub_dev ON sync_batches(hub_id, device_dir, file_name);

        CREATE TABLE IF NOT EXISTS chat_sync_events (
            cursor INTEGER PRIMARY KEY AUTOINCREMENT,
            space_id TEXT NOT NULL,
            chat_id TEXT NOT NULL,
            message_id TEXT NOT NULL,
            client_msg_id TEXT,
            role TEXT NOT NULL,
            text TEXT NOT NULL,
            state TEXT NOT NULL,
            parent_id TEXT,
            model_id TEXT,
            provider_label TEXT,
            turn_id TEXT,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            UNIQUE(chat_id, message_id)
        );
        CREATE INDEX IF NOT EXISTS idx_chat_sync_chat_cursor ON chat_sync_events(chat_id, cursor);
        CREATE INDEX IF NOT EXISTS idx_chat_sync_turn ON chat_sync_events(turn_id);

        CREATE TABLE IF NOT EXISTS daemon_turns (
            turn_id TEXT PRIMARY KEY NOT NULL,
            space_id TEXT NOT NULL,
            chat_id TEXT NOT NULL,
            trigger_msg_id TEXT,
            assistant_msg_id TEXT NOT NULL,
            status TEXT NOT NULL,
            model_id TEXT NOT NULL,
            dialect TEXT NOT NULL,
            started_at INTEGER NOT NULL,
            finished_at INTEGER,
            reply_text TEXT NOT NULL DEFAULT '',
            thinking_text TEXT NOT NULL DEFAULT '',
            tool_events_json TEXT NOT NULL DEFAULT '[]',
            error_text TEXT,
            ephemeral INTEGER NOT NULL DEFAULT 0,
            notify_policy TEXT NOT NULL DEFAULT 'every_turn',
            notify_threshold_secs INTEGER NOT NULL DEFAULT 15
        );
        CREATE INDEX IF NOT EXISTS idx_daemon_turns_chat ON daemon_turns(chat_id, started_at DESC);",
    )?;
    // Additive migration for pre-0.2.0 / pre-0.2.1 / pre-0.2.3 / pre-0.2.4 daemon databases.
    for alter in [
        "ALTER TABLE routines ADD COLUMN last_run_at INTEGER",
        "ALTER TABLE routines ADD COLUMN last_status TEXT",
        "ALTER TABLE routines ADD COLUMN last_error TEXT",
        "ALTER TABLE routines ADD COLUMN origin_chat_id TEXT",
        "ALTER TABLE routines ADD COLUMN notify_policy TEXT NOT NULL DEFAULT 'every_run'",
        "ALTER TABLE routines ADD COLUMN run_count INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE routines ADD COLUMN noop_count INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE routines ADD COLUMN action_count INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE routines ADD COLUMN last_noop_at INTEGER",
        "ALTER TABLE routines ADD COLUMN last_noop_summary TEXT",
        "ALTER TABLE routines ADD COLUMN last_action_at INTEGER",
        "ALTER TABLE routines ADD COLUMN last_action_summary TEXT",
        "ALTER TABLE routines ADD COLUMN last_output_summary TEXT",
        "ALTER TABLE chat_sync_events ADD COLUMN usage_json TEXT",
        "ALTER TABLE chat_sync_events ADD COLUMN steps INTEGER",
        "ALTER TABLE chat_sync_events ADD COLUMN tool_events_json TEXT",
        "ALTER TABLE chat_sync_events ADD COLUMN paused_reason TEXT",
        "ALTER TABLE chat_sync_events ADD COLUMN can_continue INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE daemon_turns ADD COLUMN usage_json TEXT NOT NULL DEFAULT '{}'",
        "ALTER TABLE daemon_turns ADD COLUMN steps INTEGER NOT NULL DEFAULT 1",
        "ALTER TABLE daemon_turns ADD COLUMN paused_reason TEXT",
        "ALTER TABLE daemon_turns ADD COLUMN can_continue INTEGER NOT NULL DEFAULT 0",
    ] {
        let _ = conn.execute(alter, []);
    }
    Ok(())
}

fn handle_command(
    conn: &Connection,
    event_tx: &broadcast::Sender<DaemonEventRecord>,
    cmd: DbCommand,
) {
    match cmd {
        DbCommand::UpsertMeta { key, value, reply } => {
            let res = conn
                .execute(
                    "INSERT INTO daemon_meta(key, value) VALUES (?1, ?2)
                     ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                    params![key, value],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::GetMeta { key, reply } => {
            let res = conn
                .query_row(
                    "SELECT value FROM daemon_meta WHERE key = ?1",
                    params![key],
                    |r| r.get(0),
                )
                .optional()
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::DeleteMeta { key, reply } => {
            let res = conn
                .execute("DELETE FROM daemon_meta WHERE key = ?1", params![key])
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::UpsertPairedDevice { device, reply } => {
            let res = conn
                .execute(
                    "INSERT INTO paired_devices(device_id, label, pubkey_hex, paired_at, last_seen_at, revoked)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6)
                     ON CONFLICT(device_id) DO UPDATE SET
                        label = excluded.label,
                        pubkey_hex = excluded.pubkey_hex,
                        last_seen_at = COALESCE(excluded.last_seen_at, paired_devices.last_seen_at),
                        revoked = excluded.revoked",
                    params![
                        device.device_id,
                        device.label,
                        device.pubkey_hex.to_lowercase(),
                        device.paired_at,
                        device.last_seen_at,
                        if device.revoked { 1i64 } else { 0i64 }
                    ],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::GetPairedDevice { device_id, reply } => {
            let res = conn
                .query_row(
                    "SELECT device_id, label, pubkey_hex, paired_at, last_seen_at, revoked
                     FROM paired_devices WHERE device_id = ?1",
                    params![device_id],
                    |r| {
                        Ok(PairedDevice {
                            device_id: r.get(0)?,
                            label: r.get(1)?,
                            pubkey_hex: r.get(2)?,
                            paired_at: r.get(3)?,
                            last_seen_at: r.get(4)?,
                            revoked: r.get::<_, i64>(5)? != 0,
                        })
                    },
                )
                .optional()
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::TouchPairedDevice {
            device_id,
            at_ms,
            reply,
        } => {
            let res = conn
                .execute(
                    "UPDATE paired_devices SET last_seen_at = ?1 WHERE device_id = ?2",
                    params![at_ms, device_id],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::ListPairedDevices { reply } => {
            let res = (|| -> Result<Vec<PairedDevice>, DbError> {
                let mut stmt = conn.prepare(
                    "SELECT device_id, label, pubkey_hex, paired_at, last_seen_at, revoked
                     FROM paired_devices ORDER BY paired_at ASC",
                )?;
                let rows = stmt.query_map([], |r| {
                    Ok(PairedDevice {
                        device_id: r.get(0)?,
                        label: r.get(1)?,
                        pubkey_hex: r.get(2)?,
                        paired_at: r.get(3)?,
                        last_seen_at: r.get(4)?,
                        revoked: r.get::<_, i64>(5)? != 0,
                    })
                })?;
                let mut out = Vec::new();
                for r in rows {
                    out.push(r?);
                }
                Ok(out)
            })();
            let _ = reply.send(res);
        }
        DbCommand::UpsertVaultGrant { grant, reply } => {
            let res = conn
                .execute(
                    "INSERT INTO daemon_vault(grant_id, scope, label, provider_or_server, nonce_hex, ciphertext_b64, expires_at, created_at, revoked)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
                     ON CONFLICT(grant_id) DO UPDATE SET
                        scope = excluded.scope,
                        label = excluded.label,
                        provider_or_server = excluded.provider_or_server,
                        nonce_hex = excluded.nonce_hex,
                        ciphertext_b64 = excluded.ciphertext_b64,
                        expires_at = excluded.expires_at,
                        revoked = excluded.revoked",
                    params![
                        grant.grant_id,
                        grant.scope,
                        grant.label,
                        grant.provider_or_server,
                        grant.nonce_hex,
                        grant.ciphertext_b64,
                        grant.expires_at,
                        grant.created_at,
                        if grant.revoked { 1i64 } else { 0i64 }
                    ],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::GetVaultGrant { grant_id, reply } => {
            let res = conn
                .query_row(
                    "SELECT grant_id, scope, label, provider_or_server, nonce_hex, ciphertext_b64, expires_at, created_at, revoked
                     FROM daemon_vault WHERE grant_id = ?1",
                    params![grant_id],
                    row_to_vault_grant,
                )
                .optional()
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::FindActiveVaultGrant {
            scope,
            provider_or_server,
            now_ms,
            reply,
        } => {
            let res = conn
                .query_row(
                    "SELECT grant_id, scope, label, provider_or_server, nonce_hex, ciphertext_b64, expires_at, created_at, revoked
                     FROM daemon_vault
                     WHERE scope = ?1 AND provider_or_server = ?2 AND revoked = 0
                       AND (expires_at IS NULL OR expires_at > ?3)
                     ORDER BY created_at DESC LIMIT 1",
                    params![scope, provider_or_server, now_ms],
                    row_to_vault_grant,
                )
                .optional()
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::ListVaultGrantSummaries { reply } => {
            let res = (|| -> Result<Vec<VaultGrantSummary>, DbError> {
                let mut stmt = conn.prepare(
                    "SELECT grant_id, scope, label, provider_or_server, expires_at, created_at, revoked
                     FROM daemon_vault ORDER BY created_at DESC",
                )?;
                let rows = stmt.query_map([], |r| {
                    Ok(VaultGrantSummary {
                        grant_id: r.get(0)?,
                        scope: r.get(1)?,
                        label: r.get(2)?,
                        provider_or_server: r.get(3)?,
                        expires_at: r.get(4)?,
                        created_at: r.get(5)?,
                        revoked: r.get::<_, i64>(6)? != 0,
                    })
                })?;
                let mut out = Vec::new();
                for r in rows {
                    out.push(r?);
                }
                Ok(out)
            })();
            let _ = reply.send(res);
        }
        DbCommand::RevokeVaultGrant { grant_id, reply } => {
            let res = conn
                .execute(
                    "UPDATE daemon_vault SET revoked = 1 WHERE grant_id = ?1",
                    params![grant_id],
                )
                .map(|n| n > 0)
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::UpsertRoutine { routine, reply } => {
            let notify_policy = if routine.notify_policy.trim().is_empty() {
                default_routine_notify_policy()
            } else {
                routine.notify_policy
            };
            let res = conn
                .execute(
                    "INSERT INTO routines(
                        routine_id, space_id, origin_chat_id, name, cron_expr, timezone, missed_policy,
                        steps_json, enabled, updated_at, last_run_at, last_status, last_error,
                        notify_policy, run_count, noop_count, action_count, last_noop_at,
                        last_noop_summary, last_action_at, last_action_summary, last_output_summary
                     )
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20, ?21, ?22)
                     ON CONFLICT(routine_id) DO UPDATE SET
                        space_id = excluded.space_id,
                        origin_chat_id = COALESCE(excluded.origin_chat_id, routines.origin_chat_id),
                        name = excluded.name,
                        cron_expr = excluded.cron_expr,
                        timezone = excluded.timezone,
                        missed_policy = excluded.missed_policy,
                        steps_json = excluded.steps_json,
                        enabled = excluded.enabled,
                        updated_at = excluded.updated_at,
                        last_run_at = COALESCE(excluded.last_run_at, routines.last_run_at),
                        last_status = COALESCE(excluded.last_status, routines.last_status),
                        last_error = COALESCE(excluded.last_error, routines.last_error),
                        notify_policy = excluded.notify_policy,
                        run_count = MAX(routines.run_count, excluded.run_count),
                        noop_count = MAX(routines.noop_count, excluded.noop_count),
                        action_count = MAX(routines.action_count, excluded.action_count),
                        last_noop_at = COALESCE(excluded.last_noop_at, routines.last_noop_at),
                        last_noop_summary = COALESCE(excluded.last_noop_summary, routines.last_noop_summary),
                        last_action_at = COALESCE(excluded.last_action_at, routines.last_action_at),
                        last_action_summary = COALESCE(excluded.last_action_summary, routines.last_action_summary),
                        last_output_summary = COALESCE(excluded.last_output_summary, routines.last_output_summary)",
                    params![
                        routine.routine_id,
                        routine.space_id,
                        routine.origin_chat_id,
                        routine.name,
                        routine.cron_expr,
                        routine.timezone,
                        routine.missed_policy,
                        routine.steps_json,
                        if routine.enabled { 1i64 } else { 0i64 },
                        routine.updated_at,
                        routine.last_run_at,
                        routine.last_status,
                        routine.last_error,
                        notify_policy,
                        routine.run_count,
                        routine.noop_count,
                        routine.action_count,
                        routine.last_noop_at,
                        routine.last_noop_summary,
                        routine.last_action_at,
                        routine.last_action_summary,
                        routine.last_output_summary,
                    ],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::RecordRoutineRun {
            routine_id,
            last_run_at,
            last_status,
            last_error,
            updated_at,
            is_noop,
            is_action,
            summary,
            reply,
        } => {
            let noop_inc = if is_noop { 1i64 } else { 0i64 };
            let action_inc = if is_action { 1i64 } else { 0i64 };
            let noop_at = if is_noop { Some(last_run_at) } else { None };
            let noop_summary = if is_noop { summary.clone() } else { None };
            let action_at = if is_action { Some(last_run_at) } else { None };
            let action_summary = if is_action { summary.clone() } else { None };
            let res = conn
                .execute(
                    "UPDATE routines
                     SET last_run_at = ?1,
                         last_status = ?2,
                         last_error = ?3,
                         updated_at = ?4,
                         run_count = COALESCE(run_count, 0) + 1,
                         noop_count = COALESCE(noop_count, 0) + ?5,
                         action_count = COALESCE(action_count, 0) + ?6,
                         last_noop_at = COALESCE(?7, last_noop_at),
                         last_noop_summary = COALESCE(?8, last_noop_summary),
                         last_action_at = COALESCE(?9, last_action_at),
                         last_action_summary = COALESCE(?10, last_action_summary),
                         last_output_summary = COALESCE(?11, last_output_summary)
                     WHERE routine_id = ?12",
                    params![
                        last_run_at,
                        last_status,
                        last_error,
                        updated_at,
                        noop_inc,
                        action_inc,
                        noop_at,
                        noop_summary,
                        action_at,
                        action_summary,
                        summary,
                        routine_id,
                    ],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::SetRoutineEnabled {
            routine_id,
            enabled,
            updated_at,
            reply,
        } => {
            let res = conn
                .execute(
                    "UPDATE routines SET enabled = ?1, updated_at = ?2 WHERE routine_id = ?3",
                    params![if enabled { 1i64 } else { 0i64 }, updated_at, routine_id],
                )
                .map(|n| n > 0)
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::SetRoutineNotifyPolicy {
            routine_id,
            notify_policy,
            updated_at,
            reply,
        } => {
            let res = conn
                .execute(
                    "UPDATE routines SET notify_policy = ?1, updated_at = ?2 WHERE routine_id = ?3",
                    params![notify_policy, updated_at, routine_id],
                )
                .map(|n| n > 0)
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::ListRoutines {
            only_enabled,
            reply,
        } => {
            let res = (|| -> Result<Vec<RoutineRow>, DbError> {
                let sql = if only_enabled {
                    "SELECT routine_id, space_id, origin_chat_id, name, cron_expr, timezone, missed_policy,
                            steps_json, enabled, updated_at, last_run_at, last_status, last_error,
                            notify_policy, run_count, noop_count, action_count, last_noop_at,
                            last_noop_summary, last_action_at, last_action_summary, last_output_summary
                     FROM routines WHERE enabled = 1 ORDER BY updated_at DESC"
                } else {
                    "SELECT routine_id, space_id, origin_chat_id, name, cron_expr, timezone, missed_policy,
                            steps_json, enabled, updated_at, last_run_at, last_status, last_error,
                            notify_policy, run_count, noop_count, action_count, last_noop_at,
                            last_noop_summary, last_action_at, last_action_summary, last_output_summary
                     FROM routines ORDER BY updated_at DESC"
                };
                let mut stmt = conn.prepare(sql)?;
                let rows = stmt.query_map([], |r| {
                    Ok(RoutineRow {
                        routine_id: r.get(0)?,
                        space_id: r.get(1)?,
                        origin_chat_id: r.get(2)?,
                        name: r.get(3)?,
                        cron_expr: r.get(4)?,
                        timezone: r.get(5)?,
                        missed_policy: r.get(6)?,
                        steps_json: r.get(7)?,
                        enabled: r.get::<_, i64>(8)? != 0,
                        updated_at: r.get(9)?,
                        last_run_at: r.get(10)?,
                        last_status: r.get(11)?,
                        last_error: r.get(12)?,
                        notify_policy: r
                            .get::<_, Option<String>>(13)?
                            .filter(|s| !s.trim().is_empty())
                            .unwrap_or_else(default_routine_notify_policy),
                        run_count: r.get::<_, Option<i64>>(14)?.unwrap_or(0),
                        noop_count: r.get::<_, Option<i64>>(15)?.unwrap_or(0),
                        action_count: r.get::<_, Option<i64>>(16)?.unwrap_or(0),
                        last_noop_at: r.get(17)?,
                        last_noop_summary: r.get(18)?,
                        last_action_at: r.get(19)?,
                        last_action_summary: r.get(20)?,
                        last_output_summary: r.get(21)?,
                    })
                })?;
                let mut out = Vec::new();
                for r in rows {
                    out.push(r?);
                }
                Ok(out)
            })();
            let _ = reply.send(res);
        }
        DbCommand::DeleteRoutine { routine_id, reply } => {
            let res = conn
                .execute(
                    "DELETE FROM routines WHERE routine_id = ?1",
                    params![routine_id],
                )
                .map(|n| n > 0)
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::EnsureOccurrence { occ, reply } => {
            let res = conn
                .execute(
                    "INSERT OR IGNORE INTO scheduled_occurrence(occurrence_id, routine_id, scheduled_for_ms, status, started_at, finished_at, last_error)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
                    params![
                        occ.occurrence_id,
                        occ.routine_id,
                        occ.scheduled_for_ms,
                        occ.status,
                        occ.started_at,
                        occ.finished_at,
                        occ.last_error
                    ],
                )
                .map(|n| n > 0)
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::UpdateOccurrenceStatus {
            occurrence_id,
            status,
            started_at,
            finished_at,
            last_error,
            reply,
        } => {
            let res = conn
                .execute(
                    "UPDATE scheduled_occurrence
                     SET status = ?1,
                         started_at = COALESCE(?2, started_at),
                         finished_at = COALESCE(?3, finished_at),
                         last_error = ?4
                     WHERE occurrence_id = ?5",
                    params![status, started_at, finished_at, last_error, occurrence_id],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::ListOccurrencesForRoutine {
            routine_id,
            limit,
            reply,
        } => {
            let res = (|| -> Result<Vec<ScheduledOccurrenceRow>, DbError> {
                let mut stmt = conn.prepare(
                    "SELECT occurrence_id, routine_id, scheduled_for_ms, status, started_at, finished_at, last_error
                     FROM scheduled_occurrence WHERE routine_id = ?1
                     ORDER BY scheduled_for_ms DESC LIMIT ?2",
                )?;
                let rows = stmt.query_map(params![routine_id, limit], |r| {
                    Ok(ScheduledOccurrenceRow {
                        occurrence_id: r.get(0)?,
                        routine_id: r.get(1)?,
                        scheduled_for_ms: r.get(2)?,
                        status: r.get(3)?,
                        started_at: r.get(4)?,
                        finished_at: r.get(5)?,
                        last_error: r.get(6)?,
                    })
                })?;
                let mut out = Vec::new();
                for r in rows {
                    out.push(r?);
                }
                Ok(out)
            })();
            let _ = reply.send(res);
        }
        DbCommand::LastScheduledForRoutine { routine_id, reply } => {
            let res = conn
                .query_row(
                    "SELECT MAX(scheduled_for_ms) FROM scheduled_occurrence WHERE routine_id = ?1",
                    params![routine_id],
                    |r| r.get::<_, Option<i64>>(0),
                )
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::UpsertCheckpoint { checkpoint, reply } => {
            let res = conn
                .execute(
                    "INSERT INTO routine_checkpoint(occurrence_id, step_index, output_text, tainted, updated_at)
                     VALUES (?1, ?2, ?3, ?4, ?5)
                     ON CONFLICT(occurrence_id, step_index) DO UPDATE SET
                        output_text = excluded.output_text,
                        tainted = excluded.tainted,
                        updated_at = excluded.updated_at",
                    params![
                        checkpoint.occurrence_id,
                        checkpoint.step_index,
                        checkpoint.output_text,
                        if checkpoint.tainted { 1i64 } else { 0i64 },
                        checkpoint.updated_at
                    ],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::ListCheckpoints {
            occurrence_id,
            reply,
        } => {
            let res = (|| -> Result<Vec<RoutineCheckpointRow>, DbError> {
                let mut stmt = conn.prepare(
                    "SELECT occurrence_id, step_index, output_text, tainted, updated_at
                     FROM routine_checkpoint WHERE occurrence_id = ?1 ORDER BY step_index ASC",
                )?;
                let rows = stmt.query_map(params![occurrence_id], |r| {
                    Ok(RoutineCheckpointRow {
                        occurrence_id: r.get(0)?,
                        step_index: r.get(1)?,
                        output_text: r.get(2)?,
                        tainted: r.get::<_, i64>(3)? != 0,
                        updated_at: r.get(4)?,
                    })
                })?;
                let mut out = Vec::new();
                for r in rows {
                    out.push(r?);
                }
                Ok(out)
            })();
            let _ = reply.send(res);
        }
        DbCommand::AppendEvent {
            kind,
            run_id,
            chat_id,
            payload_json,
            reply,
        } => {
            let res = insert_event_internal(conn, event_tx, kind, run_id, chat_id, payload_json);
            let _ = reply.send(res);
        }
        DbCommand::PollEvents {
            after_seq,
            limit,
            reply,
        } => {
            let res = (|| -> Result<Vec<DaemonEventRecord>, DbError> {
                let mut stmt = conn.prepare(
                    "SELECT seq, kind, run_id, chat_id, payload_json, created_at
                     FROM daemon_event_log WHERE seq > ?1 ORDER BY seq ASC LIMIT ?2",
                )?;
                let rows = stmt.query_map(params![after_seq, limit.clamp(1, 1000)], |r| {
                    Ok(DaemonEventRecord {
                        seq: r.get(0)?,
                        kind: r.get(1)?,
                        run_id: r.get(2)?,
                        chat_id: r.get(3)?,
                        payload_json: r.get(4)?,
                        created_at: r.get(5)?,
                    })
                })?;
                let mut out = Vec::new();
                for r in rows {
                    out.push(r?);
                }
                Ok(out)
            })();
            let _ = reply.send(res);
        }
        DbCommand::CreateEffect { effect, reply } => {
            let res = conn
                .execute(
                    "INSERT INTO daemon_effects(effect_id, occurrence_id, kind, target, payload_json, expected_tool_digest, status, decision_by, decision_sig_hex, result_json, last_error, created_at, updated_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)",
                    params![
                        effect.effect_id,
                        effect.occurrence_id,
                        effect.kind,
                        effect.target,
                        effect.payload_json,
                        effect.expected_tool_digest,
                        effect.status,
                        effect.decision_by,
                        effect.decision_sig_hex,
                        effect.result_json,
                        effect.last_error,
                        effect.created_at,
                        effect.updated_at
                    ],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::GetEffect { effect_id, reply } => {
            let res = get_effect_internal(conn, &effect_id);
            let _ = reply.send(res);
        }
        DbCommand::ListEffects {
            status_filter,
            reply,
        } => {
            let res = (|| -> Result<Vec<DaemonEffectRow>, DbError> {
                let mut out = Vec::new();
                if let Some(status) = status_filter {
                    let mut stmt = conn.prepare(
                        "SELECT effect_id, occurrence_id, kind, target, payload_json, expected_tool_digest, status, decision_by, decision_sig_hex, result_json, last_error, created_at, updated_at
                         FROM daemon_effects WHERE status = ?1 ORDER BY created_at DESC",
                    )?;
                    let rows = stmt.query_map(params![status], row_to_effect)?;
                    for r in rows {
                        out.push(r?);
                    }
                } else {
                    let mut stmt = conn.prepare(
                        "SELECT effect_id, occurrence_id, kind, target, payload_json, expected_tool_digest, status, decision_by, decision_sig_hex, result_json, last_error, created_at, updated_at
                         FROM daemon_effects ORDER BY created_at DESC LIMIT 200",
                    )?;
                    let rows = stmt.query_map([], row_to_effect)?;
                    for r in rows {
                        out.push(r?);
                    }
                }
                Ok(out)
            })();
            let _ = reply.send(res);
        }
        DbCommand::DecideEffect {
            effect_id,
            approved,
            decision_by,
            decision_sig_hex,
            reply,
        } => {
            let res = (|| -> Result<DaemonEffectRow, DbError> {
                let now = now_unix_millis();
                let next_status = if approved { "approved" } else { "denied" };
                let changed = conn.execute(
                    "UPDATE daemon_effects
                     SET status = ?1, decision_by = ?2, decision_sig_hex = ?3, updated_at = ?4
                     WHERE effect_id = ?5 AND status = 'pending_approval'",
                    params![next_status, decision_by, decision_sig_hex, now, effect_id],
                )?;
                if changed != 1 {
                    return Err(DbError::InvalidTransition(format!(
                        "effect {effect_id} is not pending_approval"
                    )));
                }
                get_effect_internal(conn, &effect_id)?
                    .ok_or_else(|| DbError::NotFound(effect_id))
            })();
            let _ = reply.send(res);
        }
        DbCommand::BeginEffectDispatchTx5 { effect_id, reply } => {
            // TX5 durability barrier: transition `approved -> dispatching` in an IMMEDIATE transaction
            // under PRAGMA synchronous=FULL BEFORE making any external call.
            let res = (|| -> Result<DaemonEffectRow, DbError> {
                conn.execute_batch("BEGIN IMMEDIATE;")?;
                let now = now_unix_millis();
                let changed = conn.execute(
                    "UPDATE daemon_effects SET status = 'dispatching', updated_at = ?1
                     WHERE effect_id = ?2 AND status = 'approved'",
                    params![now, effect_id],
                );
                match changed {
                    Ok(1) => {
                        conn.execute_batch("COMMIT;")?;
                        get_effect_internal(conn, &effect_id)?
                            .ok_or_else(|| DbError::NotFound(effect_id))
                    }
                    Ok(_) => {
                        let _ = conn.execute_batch("ROLLBACK;");
                        Err(DbError::InvalidTransition(format!(
                            "effect {effect_id} must be approved before TX5 dispatch"
                        )))
                    }
                    Err(e) => {
                        let _ = conn.execute_batch("ROLLBACK;");
                        Err(DbError::from(e))
                    }
                }
            })();
            let _ = reply.send(res);
        }
        DbCommand::CompleteEffect {
            effect_id,
            status,
            result_json,
            last_error,
            reply,
        } => {
            let res = (|| -> Result<DaemonEffectRow, DbError> {
                let now = now_unix_millis();
                let changed = conn.execute(
                    "UPDATE daemon_effects
                     SET status = ?1, result_json = ?2, last_error = ?3, updated_at = ?4
                     WHERE effect_id = ?5 AND status = 'dispatching'",
                    params![status, result_json, last_error, now, effect_id],
                )?;
                if changed != 1 {
                    return Err(DbError::InvalidTransition(format!(
                        "effect {effect_id} is not in dispatching state"
                    )));
                }
                get_effect_internal(conn, &effect_id)?
                    .ok_or_else(|| DbError::NotFound(effect_id))
            })();
            let _ = reply.send(res);
        }
        DbCommand::RecoverInFlightEffects { reply } => {
            let res = (|| -> Result<Vec<String>, DbError> {
                conn.execute_batch("BEGIN IMMEDIATE;")?;
                let inner = (|| -> Result<(Vec<String>, Vec<DaemonEventRecord>), DbError> {
                    let mut stmt = conn.prepare(
                        "SELECT effect_id FROM daemon_effects WHERE status = 'dispatching'",
                    )?;
                    let ids: Vec<String> = stmt
                        .query_map([], |r| r.get(0))?
                        .collect::<Result<Vec<_>, _>>()?;
                    drop(stmt);

                    let now = now_unix_millis();
                    let mut created_events = Vec::with_capacity(ids.len());
                    for id in &ids {
                        conn.execute(
                            "UPDATE daemon_effects
                             SET status = 'outcome_unknown',
                                 last_error = 'daemon restarted mid-dispatch (TX5 recovery)',
                                 updated_at = ?1
                             WHERE effect_id = ?2 AND status = 'dispatching'",
                            params![now, id],
                        )?;
                        let payload_json = serde_json::json!({
                            "effect_id": id,
                            "reason": "crash_recovery_in_flight"
                        })
                        .to_string();
                        conn.execute(
                            "INSERT INTO daemon_event_log(kind, run_id, chat_id, payload_json, created_at)
                             VALUES (?1, ?2, ?3, ?4, ?5)",
                            params!["effect.outcome_unknown", Some(id.clone()), Option::<String>::None, payload_json, now],
                        )?;
                        let seq = conn.last_insert_rowid();
                        created_events.push(DaemonEventRecord {
                            seq,
                            kind: "effect.outcome_unknown".to_string(),
                            run_id: Some(id.clone()),
                            chat_id: None,
                            payload_json,
                            created_at: now,
                        });
                    }
                    Ok((ids, created_events))
                })();
                match inner {
                    Ok((ids, events)) => {
                        conn.execute_batch("COMMIT;")?;
                        for ev in events {
                            let _ = event_tx.send(ev);
                        }
                        Ok(ids)
                    }
                    Err(e) => {
                        let _ = conn.execute_batch("ROLLBACK;");
                        Err(e)
                    }
                }
            })();
            let _ = reply.send(res);
        }
        DbCommand::UpsertMcpServer { server, reply } => {
            let res = conn
                .execute(
                    "INSERT INTO hosted_mcp_servers(server_id, label, transport, command, args_json, cwd, env_grant_id, remote_url, enabled, consecutive_failures, circuit_open, created_at, updated_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
                     ON CONFLICT(server_id) DO UPDATE SET
                        label = excluded.label,
                        transport = excluded.transport,
                        command = excluded.command,
                        args_json = excluded.args_json,
                        cwd = excluded.cwd,
                        env_grant_id = excluded.env_grant_id,
                        remote_url = excluded.remote_url,
                        enabled = excluded.enabled,
                        updated_at = excluded.updated_at",
                    params![
                        server.server_id,
                        server.label,
                        server.transport,
                        server.command,
                        server.args_json,
                        server.cwd,
                        server.env_grant_id,
                        server.remote_url,
                        if server.enabled { 1i64 } else { 0i64 },
                        server.consecutive_failures,
                        if server.circuit_open { 1i64 } else { 0i64 },
                        server.created_at,
                        server.updated_at
                    ],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::GetMcpServer { server_id, reply } => {
            let res = get_mcp_server_internal(conn, &server_id);
            let _ = reply.send(res);
        }
        DbCommand::ListMcpServers { reply } => {
            let res = (|| -> Result<Vec<HostedMcpServerRow>, DbError> {
                let mut stmt = conn.prepare(
                    "SELECT server_id, label, transport, command, args_json, cwd, env_grant_id, remote_url, enabled, consecutive_failures, circuit_open, created_at, updated_at
                     FROM hosted_mcp_servers ORDER BY created_at ASC",
                )?;
                let rows = stmt.query_map([], row_to_mcp_server)?;
                let mut out = Vec::new();
                for r in rows {
                    out.push(r?);
                }
                Ok(out)
            })();
            let _ = reply.send(res);
        }
        DbCommand::DeleteMcpServer { server_id, reply } => {
            let res = conn
                .execute(
                    "DELETE FROM hosted_mcp_servers WHERE server_id = ?1",
                    params![server_id],
                )
                .map(|n| n > 0)
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::RecordMcpOutcome {
            server_id,
            success,
            threshold,
            reply,
        } => {
            let res = (|| -> Result<HostedMcpServerRow, DbError> {
                let now = now_unix_millis();
                if success {
                    conn.execute(
                        "UPDATE hosted_mcp_servers SET consecutive_failures = 0, circuit_open = 0, updated_at = ?1 WHERE server_id = ?2",
                        params![now, server_id],
                    )?;
                } else {
                    conn.execute(
                        "UPDATE hosted_mcp_servers
                         SET consecutive_failures = consecutive_failures + 1,
                             circuit_open = CASE WHEN consecutive_failures + 1 >= ?1 THEN 1 ELSE circuit_open END,
                             updated_at = ?2
                         WHERE server_id = ?3",
                        params![threshold, now, server_id],
                    )?;
                }
                get_mcp_server_internal(conn, &server_id)?
                    .ok_or_else(|| DbError::NotFound(server_id))
            })();
            let _ = reply.send(res);
        }
        DbCommand::ResetMcpCircuit { server_id, reply } => {
            let res = conn
                .execute(
                    "UPDATE hosted_mcp_servers SET consecutive_failures = 0, circuit_open = 0, enabled = 1, updated_at = ?1 WHERE server_id = ?2",
                    params![now_unix_millis(), server_id],
                )
                .map(|n| n > 0)
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::ListSyncPeers { hub_id, reply } => {
            let res = (|| -> Result<Vec<String>, DbError> {
                let mut stmt = conn.prepare(
                    "SELECT DISTINCT device_dir FROM sync_batches WHERE hub_id = ?1 ORDER BY device_dir ASC",
                )?;
                let rows = stmt.query_map(params![hub_id], |r| r.get::<_, String>(0))?;
                let mut out = Vec::new();
                for r in rows {
                    out.push(r?);
                }
                Ok(out)
            })();
            let _ = reply.send(res);
        }
        DbCommand::ListSyncBatches {
            hub_id,
            device_dir,
            after_file,
            reply,
        } => {
            let res = (|| -> Result<Vec<String>, DbError> {
                let mut out = Vec::new();
                if let Some(after) = after_file.filter(|s| !s.is_empty()) {
                    let mut stmt = conn.prepare(
                        "SELECT file_name FROM sync_batches
                         WHERE hub_id = ?1 AND device_dir = ?2 AND file_name > ?3
                         ORDER BY file_name ASC",
                    )?;
                    let rows = stmt.query_map(params![hub_id, device_dir, after], |r| r.get::<_, String>(0))?;
                    for r in rows {
                        out.push(r?);
                    }
                } else {
                    let mut stmt = conn.prepare(
                        "SELECT file_name FROM sync_batches
                         WHERE hub_id = ?1 AND device_dir = ?2
                         ORDER BY file_name ASC",
                    )?;
                    let rows = stmt.query_map(params![hub_id, device_dir], |r| r.get::<_, String>(0))?;
                    for r in rows {
                        out.push(r?);
                    }
                }
                Ok(out)
            })();
            let _ = reply.send(res);
        }
        DbCommand::PutSyncBatch {
            hub_id,
            device_dir,
            file_name,
            envelope_b64,
            reply,
        } => {
            let res = conn
                .execute(
                    "INSERT INTO sync_batches(hub_id, device_dir, file_name, envelope_b64, created_at)
                     VALUES (?1, ?2, ?3, ?4, ?5)
                     ON CONFLICT(hub_id, device_dir, file_name) DO UPDATE SET envelope_b64 = excluded.envelope_b64",
                    params![hub_id, device_dir, file_name, envelope_b64, now_unix_millis()],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::GetSyncBatch {
            hub_id,
            device_dir,
            file_name,
            reply,
        } => {
            let res = conn
                .query_row(
                    "SELECT envelope_b64 FROM sync_batches WHERE hub_id = ?1 AND device_dir = ?2 AND file_name = ?3",
                    params![hub_id, device_dir, file_name],
                    |r| r.get::<_, String>(0),
                )
                .optional()
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::UpsertChatSyncEvent { event, reply } => {
            let res = (|| -> Result<i64, DbError> {
                let now = now_unix_millis();
                let created_at = if event.created_at > 0 { event.created_at } else { now };
                let updated_at = if event.updated_at > 0 { event.updated_at } else { now };
                conn.execute_batch("BEGIN IMMEDIATE;")?;
                let inner = (|| -> Result<i64, DbError> {
                    // Delete & re-insert on conflict so updated message revisions advance the monotonic cursor cleanly.
                    conn.execute(
                        "DELETE FROM chat_sync_events WHERE chat_id = ?1 AND message_id = ?2",
                        params![event.chat_id, event.message_id],
                    )?;
                    conn.execute(
                        "INSERT INTO chat_sync_events(
                            space_id, chat_id, message_id, client_msg_id, role, text, state,
                            parent_id, model_id, provider_label, turn_id, created_at, updated_at,
                            usage_json, steps, tool_events_json, paused_reason, can_continue
                        ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18)",
                        params![
                            event.space_id,
                            event.chat_id,
                            event.message_id,
                            event.client_msg_id,
                            event.role,
                            event.text,
                            event.state,
                            event.parent_id,
                            event.model_id,
                            event.provider_label,
                            event.turn_id,
                            created_at,
                            updated_at,
                            event.usage_json,
                            event.steps,
                            event.tool_events_json,
                            event.paused_reason,
                            if event.can_continue { 1i64 } else { 0i64 },
                        ],
                    )?;
                    Ok(conn.last_insert_rowid())
                })();
                match inner {
                    Ok(rowid) => {
                        conn.execute_batch("COMMIT;")?;
                        Ok(rowid)
                    }
                    Err(e) => {
                        let _ = conn.execute_batch("ROLLBACK;");
                        Err(e)
                    }
                }
            })();
            let _ = reply.send(res);
        }
        DbCommand::PullChatSyncEvents {
            after_cursor,
            chat_id,
            limit,
            reply,
        } => {
            let res = (|| -> Result<Vec<ChatSyncEventRow>, DbError> {
                let clamped = limit.clamp(1, 500);
                let map_row = |r: &rusqlite::Row| -> rusqlite::Result<ChatSyncEventRow> {
                    Ok(ChatSyncEventRow {
                        cursor: r.get(0)?,
                        space_id: r.get(1)?,
                        chat_id: r.get(2)?,
                        message_id: r.get(3)?,
                        client_msg_id: r.get(4)?,
                        role: r.get(5)?,
                        text: r.get(6)?,
                        state: r.get(7)?,
                        parent_id: r.get(8)?,
                        model_id: r.get(9)?,
                        provider_label: r.get(10)?,
                        turn_id: r.get(11)?,
                        created_at: r.get(12)?,
                        updated_at: r.get(13)?,
                        usage_json: r.get(14)?,
                        steps: r.get(15)?,
                        tool_events_json: r.get(16)?,
                        paused_reason: r.get(17)?,
                        can_continue: r.get::<_, Option<i64>>(18)?.unwrap_or(0) != 0,
                    })
                };
                let mut out = Vec::new();
                if let Some(cid) = chat_id.filter(|s| !s.trim().is_empty()) {
                    let mut stmt = conn.prepare(
                        "SELECT cursor, space_id, chat_id, message_id, client_msg_id, role, text, state,
                                parent_id, model_id, provider_label, turn_id, created_at, updated_at,
                                usage_json, steps, tool_events_json, paused_reason, can_continue
                         FROM chat_sync_events
                         WHERE cursor > ?1 AND chat_id = ?2
                         ORDER BY cursor ASC LIMIT ?3",
                    )?;
                    let rows = stmt.query_map(params![after_cursor, cid, clamped], map_row)?;
                    for r in rows {
                        out.push(r?);
                    }
                } else {
                    let mut stmt = conn.prepare(
                        "SELECT cursor, space_id, chat_id, message_id, client_msg_id, role, text, state,
                                parent_id, model_id, provider_label, turn_id, created_at, updated_at,
                                usage_json, steps, tool_events_json, paused_reason, can_continue
                         FROM chat_sync_events
                         WHERE cursor > ?1
                         ORDER BY cursor ASC LIMIT ?2",
                    )?;
                    let rows = stmt.query_map(params![after_cursor, clamped], map_row)?;
                    for r in rows {
                        out.push(r?);
                    }
                }
                Ok(out)
            })();
            let _ = reply.send(res);
        }
        DbCommand::PurgeChatSyncData {
            turn_id,
            chat_id,
            message_id,
            reply,
        } => {
            let res = (|| -> Result<usize, DbError> {
                conn.execute_batch("BEGIN IMMEDIATE;")?;
                let inner = (|| -> Result<usize, DbError> {
                    let mut removed = 0usize;
                    if let Some(ref tid) = turn_id {
                        removed += conn.execute("DELETE FROM chat_sync_events WHERE turn_id = ?1", params![tid])?;
                        removed += conn.execute("DELETE FROM daemon_turns WHERE turn_id = ?1", params![tid])?;
                    }
                    if let (Some(ref cid), Some(ref mid)) = (&chat_id, &message_id) {
                        removed += conn.execute(
                            "DELETE FROM chat_sync_events WHERE chat_id = ?1 AND message_id = ?2",
                            params![cid, mid],
                        )?;
                    } else if let Some(ref cid) = chat_id {
                        if turn_id.is_none() {
                            removed += conn.execute("DELETE FROM chat_sync_events WHERE chat_id = ?1", params![cid])?;
                            removed += conn.execute("DELETE FROM daemon_turns WHERE chat_id = ?1", params![cid])?;
                        }
                    }
                    Ok(removed)
                })();
                match inner {
                    Ok(removed) => {
                        conn.execute_batch("COMMIT;")?;
                        Ok(removed)
                    }
                    Err(e) => {
                        let _ = conn.execute_batch("ROLLBACK;");
                        Err(e)
                    }
                }
            })();
            let _ = reply.send(res);
        }
        DbCommand::UpsertDaemonTurn { turn, reply } => {
            let usage_json = if turn.usage_json.trim().is_empty() {
                "{}".to_string()
            } else {
                turn.usage_json
            };
            let steps = turn.steps.max(1);
            let res = conn
                .execute(
                    "INSERT INTO daemon_turns(
                        turn_id, space_id, chat_id, trigger_msg_id, assistant_msg_id, status,
                        model_id, dialect, started_at, finished_at, reply_text, thinking_text,
                        tool_events_json, error_text, ephemeral, notify_policy, notify_threshold_secs,
                        usage_json, steps, paused_reason, can_continue
                    ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20, ?21)
                    ON CONFLICT(turn_id) DO UPDATE SET
                        status = excluded.status,
                        finished_at = excluded.finished_at,
                        reply_text = excluded.reply_text,
                        thinking_text = excluded.thinking_text,
                        tool_events_json = excluded.tool_events_json,
                        error_text = excluded.error_text,
                        usage_json = excluded.usage_json,
                        steps = excluded.steps,
                        paused_reason = excluded.paused_reason,
                        can_continue = excluded.can_continue",
                    params![
                        turn.turn_id,
                        turn.space_id,
                        turn.chat_id,
                        turn.trigger_msg_id,
                        turn.assistant_msg_id,
                        turn.status,
                        turn.model_id,
                        turn.dialect,
                        turn.started_at,
                        turn.finished_at,
                        turn.reply_text,
                        turn.thinking_text,
                        turn.tool_events_json,
                        turn.error_text,
                        if turn.ephemeral { 1i64 } else { 0i64 },
                        turn.notify_policy,
                        turn.notify_threshold_secs,
                        usage_json,
                        steps,
                        turn.paused_reason,
                        if turn.can_continue { 1i64 } else { 0i64 },
                    ],
                )
                .map(|_| ())
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::GetDaemonTurn { turn_id, reply } => {
            let res = conn
                .query_row(
                    "SELECT turn_id, space_id, chat_id, trigger_msg_id, assistant_msg_id, status,
                            model_id, dialect, started_at, finished_at, reply_text, thinking_text,
                            tool_events_json, error_text, ephemeral, notify_policy, notify_threshold_secs,
                            usage_json, steps, paused_reason, can_continue
                     FROM daemon_turns WHERE turn_id = ?1",
                    params![turn_id],
                    |r| {
                        Ok(DaemonTurnRow {
                            turn_id: r.get(0)?,
                            space_id: r.get(1)?,
                            chat_id: r.get(2)?,
                            trigger_msg_id: r.get(3)?,
                            assistant_msg_id: r.get(4)?,
                            status: r.get(5)?,
                            model_id: r.get(6)?,
                            dialect: r.get(7)?,
                            started_at: r.get(8)?,
                            finished_at: r.get(9)?,
                            reply_text: r.get(10)?,
                            thinking_text: r.get(11)?,
                            tool_events_json: r.get(12)?,
                            error_text: r.get(13)?,
                            ephemeral: r.get::<_, i64>(14)? != 0,
                            notify_policy: r.get(15)?,
                            notify_threshold_secs: r.get(16)?,
                            usage_json: r.get::<_, Option<String>>(17)?.unwrap_or_else(|| "{}".to_string()),
                            steps: r.get::<_, Option<i64>>(18)?.unwrap_or(1),
                            paused_reason: r.get(19)?,
                            can_continue: r.get::<_, Option<i64>>(20)?.unwrap_or(0) != 0,
                        })
                    },
                )
                .optional()
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
        DbCommand::FailOrphanedRunningTurns { reply } => {
            let now = now_unix_millis();
            let res = conn
                .execute(
                    "UPDATE daemon_turns
                     SET status = 'failed',
                         finished_at = COALESCE(finished_at, ?1),
                         error_text = COALESCE(error_text, 'daemon restarted while turn was running')
                     WHERE status = 'running'",
                    params![now],
                )
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
    }
}

fn insert_event_internal(
    conn: &Connection,
    event_tx: &broadcast::Sender<DaemonEventRecord>,
    kind: String,
    run_id: Option<String>,
    chat_id: Option<String>,
    payload_json: String,
) -> Result<DaemonEventRecord, DbError> {
    let created_at = now_unix_millis();
    conn.execute(
        "INSERT INTO daemon_event_log(kind, run_id, chat_id, payload_json, created_at)
         VALUES (?1, ?2, ?3, ?4, ?5)",
        params![kind, run_id, chat_id, payload_json, created_at],
    )?;
    let seq = conn.last_insert_rowid();
    let rec = DaemonEventRecord {
        seq,
        kind,
        run_id,
        chat_id,
        payload_json,
        created_at,
    };
    let _ = event_tx.send(rec.clone());
    Ok(rec)
}

fn row_to_vault_grant(r: &rusqlite::Row<'_>) -> rusqlite::Result<VaultGrantRow> {
    Ok(VaultGrantRow {
        grant_id: r.get(0)?,
        scope: r.get(1)?,
        label: r.get(2)?,
        provider_or_server: r.get(3)?,
        nonce_hex: r.get(4)?,
        ciphertext_b64: r.get(5)?,
        expires_at: r.get(6)?,
        created_at: r.get(7)?,
        revoked: r.get::<_, i64>(8)? != 0,
    })
}

fn row_to_effect(r: &rusqlite::Row<'_>) -> rusqlite::Result<DaemonEffectRow> {
    Ok(DaemonEffectRow {
        effect_id: r.get(0)?,
        occurrence_id: r.get(1)?,
        kind: r.get(2)?,
        target: r.get(3)?,
        payload_json: r.get(4)?,
        expected_tool_digest: r.get(5)?,
        status: r.get(6)?,
        decision_by: r.get(7)?,
        decision_sig_hex: r.get(8)?,
        result_json: r.get(9)?,
        last_error: r.get(10)?,
        created_at: r.get(11)?,
        updated_at: r.get(12)?,
    })
}

fn get_effect_internal(conn: &Connection, effect_id: &str) -> Result<Option<DaemonEffectRow>, DbError> {
    conn.query_row(
        "SELECT effect_id, occurrence_id, kind, target, payload_json, expected_tool_digest, status, decision_by, decision_sig_hex, result_json, last_error, created_at, updated_at
         FROM daemon_effects WHERE effect_id = ?1",
        params![effect_id],
        row_to_effect,
    )
    .optional()
    .map_err(DbError::from)
}

fn row_to_mcp_server(r: &rusqlite::Row<'_>) -> rusqlite::Result<HostedMcpServerRow> {
    Ok(HostedMcpServerRow {
        server_id: r.get(0)?,
        label: r.get(1)?,
        transport: r.get(2)?,
        command: r.get(3)?,
        args_json: r.get(4)?,
        cwd: r.get(5)?,
        env_grant_id: r.get(6)?,
        remote_url: r.get(7)?,
        enabled: r.get::<_, i64>(8)? != 0,
        consecutive_failures: r.get(9)?,
        circuit_open: r.get::<_, i64>(10)? != 0,
        created_at: r.get(11)?,
        updated_at: r.get(12)?,
    })
}

fn get_mcp_server_internal(
    conn: &Connection,
    server_id: &str,
) -> Result<Option<HostedMcpServerRow>, DbError> {
    conn.query_row(
        "SELECT server_id, label, transport, command, args_json, cwd, env_grant_id, remote_url, enabled, consecutive_failures, circuit_open, created_at, updated_at
         FROM hosted_mcp_servers WHERE server_id = ?1",
        params![server_id],
        row_to_mcp_server,
    )
    .optional()
    .map_err(DbError::from)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn tx5_effect_dispatch_and_crash_recovery_marks_outcome_unknown() {
        let db = DaemonDb::open_in_memory().expect("open db");
        let now = now_unix_millis();
        db.create_effect(DaemonEffectRow {
            effect_id: "eff_1".into(),
            occurrence_id: None,
            kind: "mcp.call".into(),
            target: "srv1/write_file".into(),
            payload_json: "{}".into(),
            expected_tool_digest: Some("abc".into()),
            status: "pending_approval".into(),
            decision_by: None,
            decision_sig_hex: None,
            result_json: None,
            last_error: None,
            created_at: now,
            updated_at: now,
        })
        .await
        .expect("create effect");

        // Cannot dispatch before approval.
        assert!(db.begin_effect_dispatch_tx5("eff_1".into()).await.is_err());

        // Approve -> TX5 dispatching.
        let approved = db
            .decide_effect("eff_1".into(), true, "dev_1".into(), "sig_hex".into())
            .await
            .expect("approve");
        assert_eq!(approved.status, "approved");

        let dispatching = db
            .begin_effect_dispatch_tx5("eff_1".into())
            .await
            .expect("tx5");
        assert_eq!(dispatching.status, "dispatching");

        // Simulate daemon restart mid-flight -> crash recovery moves it to outcome_unknown.
        let recovered = db.recover_in_flight_effects().await.expect("recover");
        assert_eq!(recovered, vec!["eff_1".to_string()]);
        let after = db.get_effect("eff_1".into()).await.unwrap().unwrap();
        assert_eq!(after.status, "outcome_unknown");

        // Event log recorded the crash recovery monotonically.
        let events = db.poll_events(0, 50).await.expect("poll");
        assert_eq!(events.len(), 1);
        assert_eq!(events[0].kind, "effect.outcome_unknown");
        assert_eq!(events[0].seq, 1);
        DbCommand::FailOrphanedRunningTurns { reply } => {
            let now = now_unix_millis();
            let res = conn
                .execute(
                    "UPDATE daemon_turns
                     SET status = 'failed',
                         finished_at = COALESCE(finished_at, ?1),
                         error_text = COALESCE(error_text, 'daemon restarted while turn was running')
                     WHERE status = 'running'",
                    params![now],
                )
                .map_err(DbError::from);
            let _ = reply.send(res);
        }
    }
}
