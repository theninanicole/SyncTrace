import { API_BASE_URL } from '../api';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { supabase } from '../supabaseClient';
import { flushSync } from 'react-dom';
import {
  analyzeSubmission,
  fetchAiRuntimeSettings,
  fetchClassRoster,
  fetchHistoryItem,
  fetchTeacherHistory,
  fetchEvaluatedFileIds,
  fetchTeacherSettings,
  fetchTeacherSubmissions,
  fetchPromptTemplates,
  saveEvaluation,
  saveMultipleSettings,
  saveSetting,
  sendEvaluation,
  softDeleteReport,
  restoreReport,
  fetchHiddenSubmissionIds,
  hideSubmission,
  restoreSubmission,
  clearAllHistory,
} from '../services/dashboardService';
import {
  buildFilterOptions,
  DOC_TYPES,
  extractSubmissionMeta,
  filterSubmissions,
  mergeSectionOptions,
  sameSection,
  sortSubmissions,
} from '../utils/dashboardUtils';

// ── Tiny UUID helper (no dependency needed) ───────────────────────────────────
function generateSessionId() {
  return crypto.randomUUID
    ? crypto.randomUUID()
    : Math.random().toString(36).slice(2) + Date.now().toString(36);
}

// Trash entries are either a bare report id (older entries) or { id, evaluatedAt }.
const trashEntryId = (entry) => (entry && typeof entry === 'object' ? entry.id : entry);

function trashEntryMatches(entry, log) {
  if (trashEntryId(entry) !== log.id) return false;
  const stamp = entry && typeof entry === 'object' ? entry.evaluatedAt : null;
  return !stamp || stamp === log.evaluatedAt;
}

export function useTeacherDashboard(showToast) {
  const TRASHED_REPORTS_KEY = 'ieee-docs-trashed-report-ids';
  const [currentView, setCurrentView] = useState('submissions');
  const [files, setFiles] = useState([]);
  const [loading, setLoading] = useState(true);
  const [isSyncing, setIsSyncing] = useState(false);
  const [error, setError] = useState('');
  const [sortConfig, setSortConfig] = useState({ key: 'date', direction: 'desc' });
  const [selectedStudent, setSelectedStudent] = useState('');
  const [selectedSection, setSelectedSection] = useState('');
  const [selectedTeamCode, setSelectedTeamCode] = useState('');
  const [selectedDocType, setSelectedDocType] = useState('');
  const [searchQuery, setSearchQuery] = useState('');

  const [isAnalyzeOpen, setIsAnalyzeOpen] = useState(false);
  const [customRules, setCustomRules] = useState('');
  const [selectedFile, setSelectedFile] = useState(null);
  const [aiResult, setAiResult] = useState('');
  const [aiImages, setAiImages] = useState([]);
  const [isAnalyzing, setIsAnalyzing] = useState(false);

  const historyLoadAbortRef = useRef(false);

  // ── SSE progress state ────────────────────────────────────────────────────
  const [analysisProgress, setAnalysisProgress] = useState({
    currentStep: '',
    currentMessage: '',
    percent: 0,
    isRetrying: false,
  });

  const [historyLogs, setHistoryLogs] = useState([]);
  const [loadingHistory, setLoadingHistory] = useState(false);
  const [selectedHistoryItem, setSelectedHistoryItem] = useState(null);
  const [isEditingReport, setIsEditingReport] = useState(false);
  const [editedReportText, setEditedReportText] = useState('');
  const [editedTeacherFeedback, setEditedTeacherFeedback] = useState('');
  const [reportSearchQuery, setReportSearchQuery] = useState('');
  const [reportStatusFilter, setReportStatusFilter] = useState('');
  const [reportDocTypeFilter, setReportDocTypeFilter] = useState('');
  const [reportSelectedStudent, setReportSelectedStudent] = useState('');
  const [reportSelectedSection, setReportSelectedSection] = useState('');
  const [reportSelectedTeamCode, setReportSelectedTeamCode] = useState('');

  const [hiddenSubmissionIds, setHiddenSubmissionIds] = useState([]);
  const [trashedReportIds, setTrashedReportIds] = useState(() => {
    try {
      const stored = JSON.parse(localStorage.getItem(TRASHED_REPORTS_KEY) || '[]');
      return Array.isArray(stored) ? stored : [];
    } catch {
      return [];
    }
  });

  // A trashed report is remembered with its evaluation time. Report ids restart when the
  // database is reset or replaced, and an id alone would then hide an unrelated new report.
  const isReportTrashed = useCallback(
    (log) => Boolean(log) && trashedReportIds.some((entry) => trashEntryMatches(entry, log)),
    [trashedReportIds],
  );

  const [settings, setSettings] = useState([]);
  const [editedSettings, setEditedSettings] = useState({});
  const [loadingSettings, setLoadingSettings] = useState(false);
  const [isSavingAll, setIsSavingAll] = useState(false);
  const [aiRuntimeSettings, setAiRuntimeSettings] = useState(null);
  const [promptTemplates, setPromptTemplates] = useState([]);
  const [roster, setRoster] = useState([]);

  const analysisAbortRef  = useRef(null);
  const sseRef            = useRef(null);   // holds the EventSource
  const sessionIdRef      = useRef(null);   // current analysis session ID
  const selectedFileRef   = useRef(null);
  const isAnalyzeOpenRef  = useRef(false);
  const [isLoadingDetails, setIsLoadingDetails] = useState(false);

  useEffect(() => { selectedFileRef.current  = selectedFile;  }, [selectedFile]);
  useEffect(() => { isAnalyzeOpenRef.current = isAnalyzeOpen; }, [isAnalyzeOpen]);

  // ── SSE cleanup on unmount ────────────────────────────────────────────────
  useEffect(() => {
    return () => closeSse();
  }, []);

  function closeSse() {
    if (sseRef.current) {
      sseRef.current.close();
      sseRef.current = null;
    }
    sessionIdRef.current = null;
  }

  function openSse(sessionId) {
    closeSse();
    const es = new EventSource(`${API_BASE_URL}/ai/progress/${sessionId}`);
    sseRef.current    = es;
    sessionIdRef.current = sessionId;

    es.addEventListener('progress', (e) => {
      try {
        const { step, message, percent } = JSON.parse(e.data);
        setAnalysisProgress({
          currentStep:    step,
          currentMessage: message,
          percent:        percent,
          isRetrying:     step === 'RETRYING',
        });
      } catch { /* ignore parse errors */ }
    });

    es.addEventListener('done', () => {
      closeSse();
    });

    es.addEventListener('error', (e) => {
      try {
        const { error: msg } = JSON.parse(e.data || '{}');
        if (msg) showToast(`Analysis error: ${msg}`, 'error');
      } catch { /* ignore */ }
      closeSse();
    });

    es.onerror = () => {
      // Connection dropped — close silently; the HTTP response handles error UI
      closeSse();
    };
  }

  // ── Real-time subscriptions ───────────────────────────────────────────────

  useEffect(() => {
    const historyChannel = supabase
      .channel('teacher-evaluation-history')
      .on('postgres_changes', { event: '*', schema: 'public', table: 'evaluation_history' }, (payload) => {
        if (payload.eventType === 'INSERT') {
          loadHistory().catch(() => {});
        }
        if (payload.eventType === 'UPDATE') {
          // A deleted report can leave its file with no evaluation at all.
          if (payload.new.is_deleted) loadEvaluatedFileIds();
          setHistoryLogs((prev) =>
            prev.map((log) => {
              if (log.id === payload.new.id) {
                if (payload.new.is_deleted) return null;
                return { ...log, isSent: payload.new.is_sent, isDeleted: payload.new.is_deleted, version: payload.new.version };
              }
              return log;
            }).filter(Boolean)
          );
        }
        if (payload.eventType === 'DELETE') {
          loadEvaluatedFileIds();
          setHistoryLogs((prev) => prev.filter((log) => log.id !== payload.old.id));
        }
      })
      .subscribe();

    const hiddenChannel = supabase
      .channel('teacher-hidden-submissions')
      .on('postgres_changes', { event: '*', schema: 'public', table: 'hidden_submissions' }, (payload) => {
        if (payload.eventType === 'INSERT') {
          setHiddenSubmissionIds((prev) =>
            prev.includes(payload.new.file_id) ? prev : [...prev, payload.new.file_id]
          );
        }
        if (payload.eventType === 'DELETE') {
          setHiddenSubmissionIds((prev) => prev.filter((id) => id !== payload.old.file_id));
        }
      })
      .subscribe();

    const templatesChannel = supabase
      .channel('teacher-prompt-templates')
      .on('postgres_changes', { event: '*', schema: 'public', table: 'prompt_templates' }, () => {
        fetchPromptTemplates().then(setPromptTemplates).catch(() => {});
      })
      .subscribe();

    const docProfilesChannel = supabase
      .channel('teacher-doc-profiles')
      .on('postgres_changes', { event: '*', schema: 'public', table: 'professor_doc_profiles' }, () => {
        console.info('[realtime] professor_doc_profiles updated');
      })
      .subscribe();

    const classContextChannel = supabase
      .channel('teacher-class-context')
      .on('postgres_changes', { event: '*', schema: 'public', table: 'class_context_profile' }, () => {
        console.info('[realtime] class_context_profile updated');
      })
      .subscribe();

    return () => {
      supabase.removeChannel(historyChannel);
      supabase.removeChannel(hiddenChannel);
      supabase.removeChannel(templatesChannel);
      supabase.removeChannel(docProfilesChannel);
      supabase.removeChannel(classContextChannel);
    };
  }, []);

  // ── Data loaders ──────────────────────────────────────────────────────────

  async function loadSubmissions() {
    try {
      setLoading(true);
      setError('');
      const [data, hiddenIds] = await Promise.all([
        fetchTeacherSubmissions(),
        fetchHiddenSubmissionIds(),
      ]);
      setFiles(data);
      setHiddenSubmissionIds(hiddenIds);
    } catch (err) {
      setError(`Failed to load submissions: ${err.message}`);
    } finally {
      setLoading(false);
    }
  }

  // Every evaluated file, all time. The history list above is paged (latest 25), so on its own
  // it marks older evaluated submissions as never analyzed ("Run AI Analysis").
  const [evaluatedFileIds, setEvaluatedFileIds] = useState(() => new Set());

  async function loadEvaluatedFileIds() {
    try {
      const ids = await fetchEvaluatedFileIds();
      setEvaluatedFileIds(new Set(Array.isArray(ids) ? ids : []));
    } catch { /* keep the last known list; the history list still marks recent ones */ }
  }

  async function loadHistory(fileId = null, requestedLimit = 25) {
    loadEvaluatedFileIds();
    try {
      setLoadingHistory(true);
      setError('');
      const data = await fetchTeacherHistory(fileId, requestedLimit);
      setHistoryLogs(data);
    } catch (err) {
      setError(`Failed to load history: ${err.message}`);
    } finally {
      setLoadingHistory(false);
    }
  }

  async function loadSettings() {
    try {
      setLoadingSettings(true);
      setError('');
      const [allSettings, runtimeSettings] = await Promise.all([
        fetchTeacherSettings(),
        fetchAiRuntimeSettings(),
      ]);
      setSettings(allSettings);
      setAiRuntimeSettings(runtimeSettings);
      setEditedSettings({});
    } catch (err) {
      setError(`Failed to load settings: ${err.message}`);
    } finally {
      setLoadingSettings(false);
    }
  }

  async function loadAiRuntime() {
    try {
      const [runtimeSettings, templates] = await Promise.all([
        fetchAiRuntimeSettings(),
        fetchPromptTemplates(),
      ]);
      setAiRuntimeSettings(runtimeSettings);
      setPromptTemplates(templates);
    } catch { /* keep UI usable */ }
  }

  // Files evaluated in this session. The history list only shows the latest reports, and the
  // realtime feed is not always delivered, so a finished evaluation is recorded here at once
  // and the submissions table switches to "Re-Evaluate" without a page refresh.
  const [evaluatedThisSession, setEvaluatedThisSession] = useState(() => new Set());
  const evaluationWatchersRef = useRef(new Map()); // fileId -> interval id

  const markEvaluated = (fileId) => {
    if (!fileId) return;
    setEvaluatedThisSession((prev) => (prev.has(fileId) ? prev : new Set(prev).add(fileId)));
  };

  const analyzedFileIds = useMemo(
    () => new Set([...evaluatedFileIds, ...historyLogs.map((h) => h.fileId), ...evaluatedThisSession]),
    [evaluatedFileIds, historyLogs, evaluatedThisSession],
  );

  /**
   * The modal was closed while an evaluation was still running. The backend keeps going and
   * saves the result, so check for it in the background and update the row when it lands.
   */
  function watchForEvaluation(fileId) {
    if (!fileId || evaluationWatchersRef.current.has(fileId)) return;
    const POLL_MS = 8000;
    const MAX_CHECKS = 38; // about 5 minutes
    let checks = 0;
    const intervalId = setInterval(async () => {
      checks += 1;
      try {
        const latest = await fetchTeacherHistory(fileId, 1);
        if (Array.isArray(latest) && latest.length > 0) {
          stopWatching(fileId);
          markEvaluated(fileId);
          loadHistory().catch(() => {});
          return;
        }
      } catch { /* try again on the next tick */ }
      if (checks >= MAX_CHECKS) stopWatching(fileId);
    }, POLL_MS);
    evaluationWatchersRef.current.set(fileId, intervalId);
  }

  function stopWatching(fileId) {
    const intervalId = evaluationWatchersRef.current.get(fileId);
    if (intervalId) clearInterval(intervalId);
    evaluationWatchersRef.current.delete(fileId);
  }

  useEffect(() => {
    const watchers = evaluationWatchersRef.current;
    return () => {
      watchers.forEach((intervalId) => clearInterval(intervalId));
      watchers.clear();
    };
  }, []);

  useEffect(() => {
      loadSubmissions();
      loadHistory();
      loadAiRuntime();
      fetchClassRoster().then(setRoster).catch(() => {});
  }, []);

  useEffect(() => {
      if (currentView === 'reports')  loadHistory(null, 25);
      if (currentView === 'settings') loadSettings();
  }, [currentView]);

  // ── Filter options ────────────────────────────────────────────────────────

  const filterOptions = useMemo(() => {
    return buildFilterOptions(files);
  }, [files]);

  const filteredFiles = useMemo(
    () => filterSubmissions(
      files.filter((item) => !hiddenSubmissionIds.includes(item.id)),
      { selectedStudent, selectedSection, selectedTeamCode, selectedDocType, searchQuery },
    ),
    [files, hiddenSubmissionIds, selectedStudent, selectedSection, selectedTeamCode, selectedDocType, searchQuery],
  );

  const sortedFiles = useMemo(() => sortSubmissions(filteredFiles, sortConfig), [filteredFiles, sortConfig]);

  const submissionStats = useMemo(() => {
    const query = searchQuery.trim().toLowerCase();
    const isSearchingStudent = query.length > 0;
    const scoped = files.filter((item) => {
      const meta = extractSubmissionMeta(item.name);
      if (selectedSection  && !sameSection(meta.section, selectedSection))                    return false;
      if (selectedTeamCode && meta.teamCode !== selectedTeamCode.toUpperCase())               return false;
      return true;
    });
    // The class list and the submission form may write a section differently ("G4" / "G04"),
    // so compare by section key, the same way team codes are compared ignoring case.
    const scopedRoster = roster.filter((s) => {
      if (selectedSection  && !sameSection(s.section, selectedSection))                       return false;
      if (selectedTeamCode && s.groupCode?.toUpperCase() !== selectedTeamCode.toUpperCase()) return false;
      return true;
    });
    if (isSearchingStudent) {
      const matched = scoped.filter((item) => {
        const meta = extractSubmissionMeta(item.name);
        return meta.studentName.toLowerCase().includes(query);
      });
      const rosterMatched = scopedRoster.filter((s) => s.studentName?.toLowerCase().includes(query));
      const matchedNames = [...new Set([
        ...matched.map((f) => extractSubmissionMeta(f.name).studentName),
        ...rosterMatched.map((s) => s.studentName),
      ].filter(Boolean))];
      return {
        studentName: matchedNames.length === 1 ? matchedNames[0] : null,
        studentCount: matchedNames.length,
        docCounts: DOC_TYPES.map((type) => ({
          type,
          count: matched.filter((f) => extractSubmissionMeta(f.name).documentType === type).length,
        })),
      };
    }
    const studentCount = scopedRoster.length > 0
      ? scopedRoster.length
      : new Set(scoped.map((item) => extractSubmissionMeta(item.name).studentName).filter(Boolean)).size;
    return {
      studentName: null,
      studentCount,
      docCounts: DOC_TYPES.map((type) => ({
        type,
        count: scoped.filter((f) => extractSubmissionMeta(f.name).documentType === type).length,
      })),
    };
  }, [files, roster, selectedSection, selectedTeamCode, searchQuery]);

  const reportDocTypeOptions = useMemo(
    () => [...new Set(historyLogs.map((item) => extractSubmissionMeta(item.fileName).documentType).filter(Boolean))].sort((a, b) => a.localeCompare(b)),
    [historyLogs],
  );

  const reportFilterOptions = useMemo(() => {
    const students = new Set(), sections = new Set(), teamCodes = new Set();
    historyLogs.forEach((item) => {
      const meta = extractSubmissionMeta(item.fileName);
      if (meta.studentName) students.add(meta.studentName);
      if (meta.section)     sections.add(meta.section);
      if (meta.teamCode)    teamCodes.add(meta.teamCode);
    });
    if (roster.length > 0) {
      return {
        students:  [...students].sort((a, b) => a.localeCompare(b)),
        sections:  mergeSectionOptions(roster.map((s) => s.section)),
        teamCodes: [...new Set(roster.map((s) => s.groupCode).filter(Boolean))].sort((a, b) => a.localeCompare(b)),
      };
    }
    return {
      students:  [...students].sort((a, b) => a.localeCompare(b)),
      sections:  mergeSectionOptions([...sections]),
      teamCodes: [...teamCodes].sort((a, b) => a.localeCompare(b)),
    };
  }, [historyLogs, roster]);

  const filteredHistoryLogs = useMemo(() => {
    const query = reportSearchQuery.trim().toLowerCase();
    return historyLogs.filter((log) => {
      if (isReportTrashed(log)) return false;
      const docType = extractSubmissionMeta(log.fileName).documentType;
      const meta    = extractSubmissionMeta(log.fileName);
      if (reportStatusFilter === 'sent'    && !log.isSent) return false;
      if (reportStatusFilter === 'pending' &&  log.isSent) return false;
      if (reportDocTypeFilter && docType !== reportDocTypeFilter) return false;
      if (reportSelectedStudent  && meta.studentName !== reportSelectedStudent)                       return false;
      if (reportSelectedSection  && !sameSection(meta.section, reportSelectedSection))              return false;
      if (reportSelectedTeamCode && meta.teamCode    !== reportSelectedTeamCode.toUpperCase())       return false;
      if (query) {
        const searchable = [log.fileName, log.isSent ? 'sent' : 'pending', log.evaluatedAt]
          .filter(Boolean).join(' ').toLowerCase();
        if (!searchable.includes(query)) return false;
      }
      return true;
    });
  }, [historyLogs, isReportTrashed, reportSearchQuery, reportStatusFilter, reportDocTypeFilter, reportSelectedStudent, reportSelectedSection, reportSelectedTeamCode]);

  const allHistoryCount = historyLogs.length;

  // ── Trash bin ─────────────────────────────────────────────────────────────

  const trashBinSummary = useMemo(() => {
    const trashedSubmissions = files
      .filter((item) => hiddenSubmissionIds.includes(item.id))
      .map((item) => ({ id: item.id, kind: 'submission', label: item.name, meta: 'Student Submission' }));
    const trashedReports = historyLogs
      .filter((item) => isReportTrashed(item))
      .map((item) => ({ id: item.id, kind: 'report', label: item.fileName, meta: 'AI Report', date: item.evaluatedAt }));
    return {
      submissionCount: trashedSubmissions.length,
      reportCount: trashedReports.length,
      trashedSubmissions,
      trashedReports,
      trashedItems: [...trashedReports, ...trashedSubmissions],
    };
  }, [files, hiddenSubmissionIds, historyLogs, isReportTrashed]);

  async function deleteReport(reportId, evaluatedAt) {
    try {
      const stamp = evaluatedAt ?? historyLogs.find((log) => log.id === reportId)?.evaluatedAt ?? null;
      setTrashedReportIds((prev) => {
        const next = [
          stamp ? { id: reportId, evaluatedAt: stamp } : reportId,
          ...prev.filter((entry) => trashEntryId(entry) !== reportId),
        ];
        localStorage.setItem(TRASHED_REPORTS_KEY, JSON.stringify(next));
        return next;
      });
      showToast('Report moved to trash.', 'success');
    } catch (err) { showToast(`Failed to delete report: ${err.message}`, 'error'); }
  }

  async function deleteSubmission(fileId) {
    try {
      await hideSubmission(fileId);
      setHiddenSubmissionIds((prev) => [...prev, fileId]);
      showToast('Submission hidden.', 'success');
    } catch (err) { showToast(`Failed to hide submission: ${err.message}`, 'error'); }
  }

  async function restoreSelectedTrashItems(selectedItems = []) {
    const items = selectedItems.filter(Boolean);
    if (!items.length) { showToast('Select one or more trashed items to restore.', 'success'); return; }
    try {
      const submissionsToRestore = items.filter((item) => item.kind === 'submission');
      if (submissionsToRestore.length) {
        await Promise.all(submissionsToRestore.map((item) => restoreSubmission(item.id)));
      }
      const restoredSubmissionIds = submissionsToRestore.map((item) => item.id);
      const restoredReportIds = items.filter((i) => i.kind === 'report').map((i) => i.id);
      setHiddenSubmissionIds((prev) => prev.filter((id) => !restoredSubmissionIds.includes(id)));
      if (restoredReportIds.length) {
        setTrashedReportIds((prev) => {
          const next = prev.filter((entry) => !restoredReportIds.includes(trashEntryId(entry)));
          localStorage.setItem(TRASHED_REPORTS_KEY, JSON.stringify(next));
          return next;
        });
      }
      showToast(`Restored ${items.length} item(s).`, 'success');
    } catch (err) { showToast(`Failed to restore items: ${err.message}`, 'error'); }
  }

  async function safeEmptyAllTrashBins() {
    if (!hiddenSubmissionIds.length && !trashedReportIds.length) { showToast('Trash bins are already empty.', 'success'); return; }
    try {
      // Skip trash entries that point at a different report than the one now holding that id.
      const idsToDelete = [...new Set(
        trashedReportIds
          .filter((entry) => {
            const loaded = historyLogs.find((log) => log.id === trashEntryId(entry));
            return !loaded || trashEntryMatches(entry, loaded);
          })
          .map(trashEntryId),
      )];
      const trashDeletes = idsToDelete.length
        ? Promise.all(idsToDelete.map((id) => softDeleteReport(id)))
        : Promise.resolve();
      const restoreSubmissions = hiddenSubmissionIds.length
        ? Promise.all(hiddenSubmissionIds.map((id) => restoreSubmission(id)))
        : Promise.resolve();
      await Promise.all([trashDeletes, restoreSubmissions]);
      setHiddenSubmissionIds([]);
      setTrashedReportIds(() => {
        localStorage.setItem(TRASHED_REPORTS_KEY, JSON.stringify([]));
        return [];
      });
      if (idsToDelete.length) {
        setHistoryLogs((prev) => prev.filter((log) => !idsToDelete.includes(log.id)));
        loadEvaluatedFileIds();
      }
      showToast('Trash cleared.', 'success');
    } catch (err) { showToast(`Failed to empty trash: ${err.message}`, 'error'); }
  }

  // ── Submissions ───────────────────────────────────────────────────────────

  function clearReportFilters() {
    setReportSelectedStudent(''); setReportSelectedSection(''); setReportSelectedTeamCode('');
    setReportStatusFilter(''); setReportDocTypeFilter(''); setReportSearchQuery('');
  }

  async function handleManualSync() {
    if (loading || isSyncing) return;
    try {
      setIsSyncing(true); setError('');
      const [data, hiddenIds] = await Promise.all([fetchTeacherSubmissions(), fetchHiddenSubmissionIds()]);
      setFiles(data); setHiddenSubmissionIds(hiddenIds);
      showToast('Submissions synced successfully.', 'success');
    } catch (err) { setError(`Sync failed: ${err.message}`); }
    finally { setIsSyncing(false); }
  }

  function requestSort(key) {
    const direction = sortConfig.key === key && sortConfig.direction === 'asc' ? 'desc' : 'asc';
    setSortConfig({ key, direction });
  }

  function clearFilters() {
    setSelectedStudent(''); setSelectedSection(''); setSelectedTeamCode('');
    setSelectedDocType(''); setSearchQuery('');
  }

  // ── Analyze modal ─────────────────────────────────────────────────────────

  function openAnalyzeModal(file) {
    if (analysisAbortRef.current && selectedFileRef.current?.id !== file?.id) {
      // The previous file's evaluation keeps running on the server; update its row when saved.
      if (!analysisAbortRef.current.signal.aborted) watchForEvaluation(selectedFileRef.current?.id);
      analysisAbortRef.current.abort();
      analysisAbortRef.current = null;
      setIsAnalyzing(false);
      closeSse();
    }
    setSelectedFile(file);
    setAiResult('');
    setCustomRules('');
    setAnalysisProgress({ currentStep: '', currentMessage: '', percent: 0, isRetrying: false });
    setIsAnalyzeOpen(true);
    loadAiRuntime();
  }

  function closeAnalyzeModal() {
    const closingFileId = selectedFileRef.current?.id;
    const stillRunning = Boolean(analysisAbortRef.current && !analysisAbortRef.current.signal.aborted);
    if (stillRunning) {
      // Closing only stops waiting here; the server finishes and saves the evaluation.
      watchForEvaluation(closingFileId);
    } else {
      // Pick up the saved report so the row and AI Reports are current without a refresh.
      loadHistory().catch(() => {});
    }
    if (analysisAbortRef.current) { analysisAbortRef.current.abort(); analysisAbortRef.current = null; }
    closeSse();
    setIsAnalyzing(false);
    setAiResult('');
    setAiImages([]);
    setCustomRules('');
    setSelectedFile(null);
    setIsAnalyzeOpen(false);
    setAnalysisProgress({ currentStep: '', currentMessage: '', percent: 0, isRetrying: false });
  }

  async function runAnalysis(modelName) {
    if (!selectedFile) return;
    if (analysisAbortRef.current && !analysisAbortRef.current.signal.aborted) return;

    const controller  = new AbortController();
    analysisAbortRef.current = controller;
    const fileToAnalyze      = selectedFile;
    const customInstructions = customRules;

    const sessionId = generateSessionId();
    setAnalysisProgress({ currentStep: '', currentMessage: '', percent: 0, isRetrying: false });
    openSse(sessionId);

    try {
      setIsAnalyzing(true);
      setAiResult('');
      setAiImages([]);
      setCustomRules('');

      const data = await analyzeSubmission(
        fileToAnalyze.id,
        fileToAnalyze.name,
        modelName,
        customInstructions,
        controller.signal,
        sessionId,
      );

      if (controller.signal.aborted) return;
      if (!isAnalyzeOpenRef.current || selectedFileRef.current?.id !== fileToAnalyze.id) return;

      // CRITICAL FIX 1: Catch "soft errors" where the backend returns 200 OK but 
      // the AI provider embedded an EVALUATION ERROR in the text (e.g. invalid model name)
      if (data.analysis && data.analysis.startsWith('EVALUATION ERROR')) {
        showToast(data.analysis, 'error');
        setAiResult('');
        setAiImages([]);
      } else {
        setAiResult(data.analysis);
        setAiImages(data.images || []);
        // Saved on the server: show the row as evaluated right away.
        markEvaluated(fileToAnalyze.id);
        stopWatching(fileToAnalyze.id);
      }
      
    } catch (err) {
      if (err.name === 'AbortError') return;
      
      // CRITICAL FIX 2: Trigger the sticky toast for hard HTTP errors
      showToast(err.message, 'error');
      
      // Clear the result state so the modal cleanly reverts to the "Pre-run" state 
      // instead of rendering a blank document card.
      setAiResult('');
      setAiImages([]);
      
    } finally {
      if (analysisAbortRef.current === controller) {
        setIsAnalyzing(false);
        analysisAbortRef.current = null;
      }
      closeSse();
    }
  }

  // ── History modal ─────────────────────────────────────────────────────────

    async function startEditingHistory(item) {
      if (!item?.id) { showToast('Cannot load report: Missing ID', 'error'); return; }

      // 1. Force React to instantly open the modal and show the spinner in exactly 1 frame
      flushSync(() => {
          setIsLoadingDetails(true);
          setSelectedHistoryItem({ id: item.id, fileName: item.fileName });
      });

      try {
          // 2. Fetch only the selected item's full details; avoid preloading the whole history set.
          const [full] = await Promise.all([
              fetchHistoryItem(item.id),
              new Promise(resolve => setTimeout(resolve, 1000)),
          ]);

          if (historyLoadAbortRef.current) return;

          // 3. Populate the modal with the real data
          setSelectedHistoryItem(full);
          setEditedReportText(full.evaluationResult || '');
          setEditedTeacherFeedback(full.teacherFeedback || '');
          setAiImages(full.extractedImages || []);

      } catch (err) {
          if (historyLoadAbortRef.current) return;
          
          // 4. On error: Close the modal so the user isn't stuck, and show the locked error toast
          showToast(`Failed to load report details: ${err.message}`, 'error');
          setSelectedHistoryItem(null); 

      } finally {
          if (!historyLoadAbortRef.current) setIsLoadingDetails(false);
      }
  }

  async function saveEditedHistory() {
    if (!selectedHistoryItem) return;
    try {
      await saveEvaluation(selectedHistoryItem.id, editedReportText, editedTeacherFeedback);
      const updated = { ...selectedHistoryItem, evaluationResult: editedReportText, teacherFeedback: editedTeacherFeedback };
      setSelectedHistoryItem(updated);
      setHistoryLogs((prev) => prev.map((log) => (log.id === updated.id ? updated : log)));
      setIsEditingReport(false);
      showToast('Evaluation updated successfully.', 'success');
    } catch (err) { showToast(`Error updating report: ${err.message}`, 'error'); }
  }

  async function sendHistoryToStudent() {
    if (!selectedHistoryItem) return;
    const id = selectedHistoryItem.id;
    // Close modal immediately for better UX
    closeHistoryModal();
    try {
      await sendEvaluation(id);
      // Update logs to mark as sent
      setHistoryLogs((prev) => prev.map((log) => (log.id === id ? { ...log, isSent: true } : log)));
      showToast('Result sent to Student Dashboard.', 'success');
    } catch (err) {
      showToast(`Error sending report: ${err.message}`, 'error');
    }
  }

  function closeHistoryModal() {
      setSelectedHistoryItem(null);
      setIsEditingReport(false);
      setIsLoadingDetails(false);
  }

  // ── Settings ──────────────────────────────────────────────────────────────

  function handleSettingChange(key, value) {
    setEditedSettings((prev) => ({ ...prev, [key]: value }));
  }

  async function saveAllSettings() {
    const keys = Object.keys(editedSettings);
    if (!keys.length) return;
    try {
      setIsSavingAll(true);
      await Promise.all(keys.map((key) => saveSetting(key, editedSettings[key])));
      showToast('All settings saved.', 'success');
      await loadSettings();
    } catch (err) { showToast(`Failed to save settings: ${err.message}`, 'error'); }
    finally { setIsSavingAll(false); }
  }

  async function saveAiSettingsBatch(payload) {
    if (!payload || !Object.keys(payload).length) return;
    try {
      setIsSavingAll(true);
      await saveMultipleSettings(payload);
      showToast('AI settings saved.', 'success');
      await loadSettings();
    } catch (err) { showToast(`Failed to save AI settings: ${err.message}`, 'error'); }
    finally { setIsSavingAll(false); }
  }

  async function dangerClearAllHistory() {
    try {
      await clearAllHistory();
      setHistoryLogs([]);
      showToast('All evaluation history cleared.', 'success');
    } catch (err) { showToast(`Failed to clear history: ${err.message}`, 'error'); }
  }

  // ── Exports ───────────────────────────────────────────────────────────────

  return {
    currentView, setCurrentView,
    files: sortedFiles,
    customRules, setCustomRules,
    filterOptions, submissionStats,
    selectedStudent, selectedSection, selectedTeamCode, selectedDocType, searchQuery,
    loading, isSyncing, analyzedFileIds, error,
    historyLogs: filteredHistoryLogs, allHistoryCount,
    reportDocTypeOptions, reportFilterOptions,
    reportSearchQuery, reportStatusFilter, reportDocTypeFilter,
    reportSelectedStudent, reportSelectedSection, reportSelectedTeamCode,
    loadingHistory,
    isLoadingDetails,
    settings, loadingSettings, aiRuntimeSettings, editedSettings, isSavingAll,
    dirtyCount: Object.keys(editedSettings).length,
    isAnalyzeOpen, setIsAnalyzeOpen, closeAnalyzeModal,
    selectedFile, aiResult, aiImages, isAnalyzing,
    analysisProgress,
    selectedHistoryItem, isEditingReport, setIsEditingReport,
    editedReportText, setEditedReportText,
    editedTeacherFeedback, setEditedTeacherFeedback,
    promptTemplates,
    handleManualSync, requestSort,
    setSelectedStudent, setSelectedSection, setSelectedTeamCode, setSelectedDocType, setSearchQuery,
    setReportSearchQuery, setReportStatusFilter, setReportDocTypeFilter,
    setReportSelectedStudent, setReportSelectedSection, setReportSelectedTeamCode,
    clearReportFilters, clearFilters,
    openAnalyzeModal, runAnalysis,
    loadHistory, startEditingHistory, saveEditedHistory, sendHistoryToStudent, closeHistoryModal,
    handleSettingChange, saveAiSettingsBatch, saveAllSettings, loadSettings,
    deleteReport, isReportTrashed, deleteSubmission, restoreSelectedTrashItems, safeEmptyAllTrashBins,
    trashBinSummary, hiddenSubmissionIds, dangerClearAllHistory,
  };
}