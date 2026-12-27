import { useInfiniteQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { StatusChip } from "@/components/ui/StatusChip";
import { useSearch } from "wouter";
import { RelativeTime } from "@/components/ui/Time";
import { imageSize } from "@/lib/images";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData, type AdminImage } from "./api";
import { AdminPage, Cell, Empty, Id, PagedView, Row, Section, SmallSelect, Table, countOf } from "./ui";
import { ListAndRecord } from "./Split";
import { ActionButton } from "./permissions";
import { PlainRecord } from "./Records";
import { ListBar } from "./Lists";
import { useListParam, useListView } from "./listView";

type Acting = { image: AdminImage; action: "block" | "unblock" };

/**
 * Renters' own images (ADR 0042): every submission by state, newest first, with what its check found. Block stops its
 * digest for every renter who has it (sessions not started are cancelled, each owner is told); Unblock lifts an admin's
 * own block. Both take a reason and are audited.
 */
export function Images() {
  const id = new URLSearchParams(useSearch()).get("id");
  return (
    <ListAndRecord
      id={id}
      label="Image"
      list={<ImageList />}
      record={(open) => (
        <PlainRecord
          title="Image"
          back="/admin/images/"
          backLabel="Images"
          page="image"
          id={open}
          read={() => adminData(adminApi.GET("/admin/v1/images/{id}", { params: { path: { id: open } } }))}
        />
      )}
    />
  );
}

function ImageList() {
  const client = useQueryClient();
  const [state, setState] = useListParam("state", "");
  const view = useListView();
  const [acting, setActing] = useState<Acting | null>(null);
  const images = useInfiniteQuery({
    queryKey: [ADMIN, "images", state, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/images", {
          params: {
            query: { ...(state ? { state } : {}), ...view, ...(pageParam ? { cursor: pageParam } : {}) },
          },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  return (
    <AdminPage title="Images" count={countOf(images, (page) => page.items)}>
      <Section title="Renters' own images">
        <div className="list-head">
          <div className="flex">
            <SmallSelect
              label="Show"
              value={state}
              onChange={setState}
              options={[
                ["", "All"],
                ["checking", "Being checked"],
                ["ready", "Ready"],
                ["blocked", "Blocked"],
                ["failed", "Not checked"],
              ]}
            />
          </div>
          <ListBar list="images" filters={{ state: "state" }} />
        </div>
        <PagedView
          query={images}
          what="the images"
          items={(page) => page.items}
          empty={<Empty title="No images" />}
        >
          {(rows) => (
            <Table
              caption="Images"
              list="images"
              sorts={{ When: "createdAt", State: "state" }}
              columns={["When", "Renter", "Image", "State", "Size", "Critical", "High", "Secrets", ""]}
            >
              {rows.map((image) => (
                <ImageRow key={image.id} image={image} onAct={setActing} />
              ))}
            </Table>
          )}
        </PagedView>
      </Section>
      <ActionSheet
        open={acting !== null}
        onOpenChange={(next) => !next && setActing(null)}
        record={acting?.image}
        typed={acting?.action === "unblock" ? acting.image.id.slice(0, 8) : undefined}
        title={acting?.action === "unblock" ? "Lift this block?" : "Block this image?"}
        change={
          acting?.action === "unblock" ? (
            <>Its digest can be checked and booked again, if the blocklist allows it.</>
          ) : (
            <>
              Its digest is blocked for every renter who has it: no new session starts, sessions not started
              are cancelled uncharged, and each owner is told.
            </>
          )
        }
        confirm={acting?.action === "unblock" ? "Unblock" : "Block"}
        onConfirm={async (reason) => {
          await adminData(
            adminApi.POST(
              acting?.action === "unblock" ? "/admin/v1/images/{id}/unblock" : "/admin/v1/images/{id}/block",
              { params: { path: { id: acting!.image.id } }, body: { reason } },
            ),
          );
          await client.invalidateQueries({ queryKey: [ADMIN] });
        }}
      />
    </AdminPage>
  );
}

/** One submission: who, what, where its check stands and what it found. */
function ImageRow({ image, onAct }: { image: AdminImage; onAct: (acting: Acting) => void }) {
  return (
    <Row>
      <Cell>
        <RelativeTime value={image.createdAt} />
      </Cell>
      <Cell>
        <Id value={image.userId} page="user" />
      </Cell>
      <Cell>
        <span className="break-all">{image.reference}</span>
        {image.privateRegistry && (
          <span className="block text-caption text-ink-subtle">private registry</span>
        )}
        {image.reason && <span className="block text-caption text-ink-subtle">{image.reason}</span>}
      </Cell>
      <Cell>
        <StatusChip size="sm" domain="image" state={image.state} />
      </Cell>
      <Cell>{image.compressedBytes == null ? "" : imageSize(image.compressedBytes)}</Cell>
      <Cell>{image.critical ?? ""}</Cell>
      <Cell>{image.high ?? ""}</Cell>
      <Cell>{image.secrets > 0 ? image.secrets : ""}</Cell>
      <Cell>
        {image.state === "blocked" && image.reason === "admin" ? (
          <ActionButton
            data-testid="unblock"
            permission="images.unblock"
            variant="quiet"
            onClick={() => onAct({ image, action: "unblock" })}
          >
            Unblock<span className="sr-only"> {image.id}</span>
          </ActionButton>
        ) : image.digest && image.state !== "blocked" ? (
          <ActionButton
            data-testid="block"
            value={image.id}
            permission="images.block"
            variant="quiet"
            onClick={() => onAct({ image, action: "block" })}
          >
            Block<span className="sr-only"> {image.id}</span>
          </ActionButton>
        ) : null}
      </Cell>
    </Row>
  );
}
