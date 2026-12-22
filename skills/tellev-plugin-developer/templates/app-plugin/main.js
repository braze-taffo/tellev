module.exports = {
  activate(ctx) {
    ctx.provide("myapp.status", () => ({
      notes: ctx.storage.get("notes") || [],
      pluginId: ctx.plugin.id
    }));
  }
};
