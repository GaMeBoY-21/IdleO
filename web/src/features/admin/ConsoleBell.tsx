import { InboxSourceContext, type InboxSource } from "@/api/inbox";
import { NotificationBell } from "@/components/shell/NotificationBell";
import { ADMIN, adminApi, adminData } from "./api";

/** The console's notices to this admin: theirs as a renter or a host stay on those sites (ADR 0026). */
const consoleInbox: InboxSource = {
  key: [ADMIN, "notifications"],
  list: (query) => adminData(adminApi.GET("/admin/v1/notifications", { params: { query } })),
  read: (choice) => adminData(adminApi.POST("/admin/v1/notifications/read", { body: choice })),
  page: null,
};

/** The bell every site shares, on the console's own notices; loaded once the console's frame is drawn. */
export function ConsoleBell() {
  return (
    <InboxSourceContext value={consoleInbox}>
      <NotificationBell />
    </InboxSourceContext>
  );
}
