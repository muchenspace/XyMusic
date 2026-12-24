import type { CreateUserInput, UpdateUserInput, UserRole, UserStatus, UserSummary } from "@/features/users/domain/models";

export interface UserEditorForm {
  id: string;
  username: string;
  displayName: string;
  bio: string;
  role: UserRole;
  status: UserStatus;
  password: string;
  version: number;
}

export type UserSaveCommand =
  | { kind: "create"; input: CreateUserInput }
  | { kind: "update"; userId: string; input: UpdateUserInput };

/**
 * Builds the create/update command from the editor form, sending only fields
 * the administrator actually changed for updates.
 */
export function buildUserSaveCommand(form: UserEditorForm, original: UserSummary | undefined): UserSaveCommand {
  if (!form.id) {
    return {
      kind: "create",
      input: { username: form.username.trim(), displayName: form.displayName.trim(), role: form.role, password: form.password },
    };
  }
  if (!original) throw new Error("没有需要保存的用户字段");
  const input: UpdateUserInput = { expectedVersion: form.version };
  if (form.username.trim() !== original.username) input.username = form.username.trim();
  if (form.displayName.trim() !== original.displayName) input.displayName = form.displayName.trim();
  if (form.bio.trim() !== (original.bio ?? "")) input.bio = form.bio.trim() || null;
  if (form.role !== original.role) input.role = form.role;
  if (form.status !== original.status) input.status = form.status;
  if (Object.keys(input).length === 1) throw new Error("没有需要保存的用户字段");
  return { kind: "update", userId: form.id, input };
}
