import { API_BASE_URL } from '../api';

import {
  analyzeDocumentWithAI,
  getClassRoster,
  getEvaluationHistory,
  getStudentReports,
  getSystemSettings,
  getAiRuntimeSettings,
  sendEvaluationToStudent,
  syncSubmissionsWithBackend,
  updateMultipleSystemSettings,
  updateEvaluationResult,
  updateSystemSetting,
  deleteEvaluationReport,
  restoreEvaluationReport,
  getHiddenSubmissionIds,
  hideSubmission as hideSubmissionApi,
  restoreSubmission as restoreSubmissionApi,
  getPromptTemplates,
  clearAllEvaluationHistory,
} from '../api';

export async function fetchPromptTemplates() {
  return getPromptTemplates();
}

export async function fetchStudentReports(groupCode) {
  return getStudentReports(groupCode);
}

export async function fetchTeacherSubmissions() {
  const data = await syncSubmissionsWithBackend();
  return Array.from(new Map(data.map((item) => [item.id, item])).values());
}

export async function fetchTeacherHistory(fileId = null, limit = 25) {
  const params = new URLSearchParams();
  if (fileId) params.set('fileId', fileId);
  params.set('limit', String(Math.max(1, Math.min(Number(limit) || 25, 100))));
  const url = `${API_BASE_URL}/ai/history${params.toString() ? `?${params.toString()}` : ''}`;
  const response = await fetch(url);
  if (!response.ok) throw new Error('Failed to fetch history.');
  return response.json();
}

/** Every file with at least one evaluation (all time), for the "Re-Evaluate" label. */
export async function fetchEvaluatedFileIds() {
  const response = await fetch(`${API_BASE_URL}/ai/history/evaluated-file-ids`);
  if (!response.ok) throw new Error('Failed to fetch evaluated files.');
  return response.json();
}

export async function fetchTeacherSettings() {
  return getSystemSettings();
}

export async function saveSetting(key, value) {
  return updateSystemSetting(key, value);
}

export async function saveMultipleSettings(payload) {
  return updateMultipleSystemSettings(payload);
}

export async function fetchAiRuntimeSettings() {
  return getAiRuntimeSettings();
}

export async function analyzeSubmission(fileId, fileName, model, customInstructions, signal, sessionId) {
  return analyzeDocumentWithAI(fileId, fileName, model, customInstructions, signal, sessionId);
}

export async function saveEvaluation(id, text, teacherFeedback) {
  return updateEvaluationResult(id, text, teacherFeedback);
}

export async function sendEvaluation(id) {
  return sendEvaluationToStudent(id);
}

export async function fetchClassRoster() {
  return getClassRoster();
}

export async function fetchHistoryItem(id) {
    // USE THE CONSTANT: This ensures it hits 8080, not 5173
    const res = await fetch(`${API_BASE_URL}/ai/history/${id}`);
    
    if (!res.ok) {
        const errorText = await res.text();
        throw new Error(`Server Error: ${errorText}`);
    }
    return res.json();
}

export async function softDeleteReport(id) {
  return deleteEvaluationReport(id);
}

export async function restoreReport(id) {
  return restoreEvaluationReport(id);
}

export async function fetchHiddenSubmissionIds() {
  return getHiddenSubmissionIds();
}

export async function hideSubmission(fileId) {
  return hideSubmissionApi(fileId);
}

export async function restoreSubmission(fileId) {
  return restoreSubmissionApi(fileId);
}

export async function clearAllHistory() {
  return clearAllEvaluationHistory();
}