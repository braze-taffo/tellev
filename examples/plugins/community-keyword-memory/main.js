module.exports = {
  activate(ctx) {
    function loadRecords(sessionId) {
      const sid = String(sessionId || "default");
      const list = ctx.storage.session(sid).get("records");
      return Array.isArray(list) ? list : [];
    }

    function saveRecords(sessionId, records) {
      const sid = String(sessionId || "default");
      ctx.storage.session(sid).set("records", records);
    }

    // Keep the original ID internally to avoid reprocessing a corrected message.
    // Older stored records only have sourceMessageId.
    function publicRecords(records) {
      return records.map((record) => {
        if (record.manual) {
          const { sourceMessageId, ...edited } = record;
          return { ...edited, sourceIds: [] };
        }
        if (Array.isArray(record.sourceIds)) return record;
        return { ...record, sourceIds: record.sourceMessageId ? [record.sourceMessageId] : [] };
      });
    }

    function tokenize(text) {
      const clean = String(text || "").toLowerCase().replace(/[^\u4e00-\u9fa5a-z0-9]+/g, " ").trim();
      if (!clean) return [];
      const tokens = new Set();
      for (const part of clean.split(/\s+/)) {
        if (!part) continue;
        if (/^[\u4e00-\u9fa5]+$/.test(part) && part.length >= 2) {
          for (let i = 0; i < part.length - 1; i++) {
            tokens.add(part.slice(i, i + 2));
          }
        } else if (part.length >= 2) {
          tokens.add(part);
        }
      }
      return Array.from(tokens);
    }

    ctx.provide("memory.record", (params) => {
      const sid = String((params && params.sessionId) || "default");
      const content = String((params && params.content) || "").trim();
      const messageId = String((params && params.messageId) || "");
      const records = loadRecords(sid);
      if (!content) {
        return {
          provider: "community.keyword-memory",
          processed: false,
          status: `第三方记忆库：${records.length} 条`,
          records: publicRecords(records)
        };
      }
      if (messageId && records.some((r) => r.sourceMessageId === messageId)) {
        return {
          provider: "community.keyword-memory",
          processed: true,
          status: `第三方记忆库：${records.length} 条`,
          records: publicRecords(records)
        };
      }
      const summary = content.replace(/\s+/g, " ").slice(0, 140);
      const tags = tokenize(summary).slice(0, 8);
      const rec = {
        id: "km-" + Date.now() + "-" + (records.length + 1),
        kind: "fact",
        subject: String((params && params.name) || "剧情记录"),
        text: summary,
        tags,
        importance: 3,
        active: true,
        manual: false,
        sourceIds: messageId ? [messageId] : [],
        sourceMessageId: messageId,
        createdAtMillis: Date.now()
      };
      records.push(rec);
      const trimmed = records.slice(-100);
      saveRecords(sid, trimmed);
      return {
        provider: "community.keyword-memory",
        processed: true,
        sessionId: sid,
        status: `第三方关键词记忆：已记录 ${trimmed.length} 条`,
        needsRebuild: false,
        records: publicRecords(trimmed)
      };
    }, "记录正文消息到第三方关键词记忆库");

    ctx.provide("memory.retrieve", (params) => {
      const sid = String((params && params.sessionId) || "default");
      const query = String((params && params.query) || "");
      const recentIds = new Set(Array.isArray(params && params.recentMessageIds) ? params.recentMessageIds : []);
      const records = publicRecords(loadRecords(sid)).filter((r) =>
        r.active !== false && !r.sourceIds.some((id) => recentIds.has(id))
      );
      if (records.length === 0) {
        return { provider: "community.keyword-memory", sessionId: sid, context: "", matchedCount: 0 };
      }
      const qTokens = tokenize(query);
      const scored = records.map((r) => {
        const hay = `${r.subject || ""} ${r.text || ""} ${(r.tags || []).join(" ")}`.toLowerCase();
        let score = r.manual ? 2 : 0;
        for (const t of qTokens) {
          if (hay.indexOf(t) >= 0) score += 3;
        }
        return { rec: r, score };
      });
      scored.sort((a, b) => (b.score - a.score) || ((b.rec.createdAtMillis || 0) - (a.rec.createdAtMillis || 0)));
      const hits = scored.filter((x) => x.score > 0).slice(0, 5);
      const chosen = hits.length > 0 ? hits.map((x) => x.rec) : records.slice(-3);
      const lines = chosen.map((r) => `- [${r.subject || "记忆"}] ${r.text}`).join("\n");
      return {
        provider: "community.keyword-memory",
        sessionId: sid,
        matchedCount: chosen.length,
        context: `[第三方关键词记忆引擎注入]\n${lines}`
      };
    }, "按关键词评分检索会话长期记忆");

    ctx.provide("memory.status", (params) => {
      const sid = String((params && params.sessionId) || "default");
      const records = loadRecords(sid);
      return {
        provider: "community.keyword-memory",
        sessionId: sid,
        enabled: true,
        vectorEnabled: false,
        needsRebuild: false,
        status: `第三方关键词记忆 · 共 ${records.length} 条`,
        records: publicRecords(records)
      };
    }, "查询第三方记忆库状态");

    ctx.provide("memory.manage", (params) => {
      const sid = String((params && params.sessionId) || "default");
      const action = String((params && params.action) || "").toLowerCase();
      let records = loadRecords(sid);
      if (action === "correct") {
        const rid = String(params.recordId || "");
        if (params.text === undefined || params.text === null) {
          records = records.filter((r) => r.id !== rid);
        } else {
          const text = String(params.text).trim();
          records = records.map((r) => (r.id === rid ? Object.assign({}, r, {
            text, tags: tokenize(text).slice(0, 8), manual: true, sourceIds: []
          }) : r));
        }
        saveRecords(sid, records);
      } else if (action === "add") {
        const text = String(params.text || "").trim();
        if (text) {
          records.push({
            id: "km-manual-" + Date.now(),
            kind: "fact",
            subject: String(params.subject || "手动记忆"),
            text,
            tags: tokenize(text).slice(0, 8),
            importance: 5,
            active: true,
            manual: true,
            createdAtMillis: Date.now()
          });
          saveRecords(sid, records);
        }
      } else if (action === "clear") {
        records = [];
        saveRecords(sid, records);
      }
      return {
        ok: true,
        provider: "community.keyword-memory",
        sessionId: sid,
        enabled: true,
        vectorEnabled: false,
        needsRebuild: false,
        status: `第三方关键词记忆 · 共 ${records.length} 条`,
        records: publicRecords(records)
      };
    }, "管理第三方记忆库（新增/修改/删除/清空）");
  }
};
