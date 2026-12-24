module.exports = {
  activate(ctx) {
    ctx.provide("app.tabs", ({ available }) => {
      const album = { page: "ui/index.html", label: "相册" };
      const routes = available.filter(id => id !== "extensions");
      // Keep the extension manager reachable, even on small displays.
      const tabs = [...routes.slice(0, 2), album, ...routes.slice(2, 5)];
      if (available.includes("extensions")) tabs.push("extensions");
      return { tabs };
    });
    ctx.provide("media.library.ui", () => ({ page: "ui/index.html" }));
  }
};
