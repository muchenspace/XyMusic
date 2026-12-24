import { z } from "zod";
import type { UserEditorForm } from "@/features/users/application/user-editor";

export const userEditorSchema = z.object({
  username: z.string().trim().regex(/^[A-Za-z0-9_]{3,32}$/, "用户名须为 3–32 位字母、数字或下划线"),
  displayName: z.string().trim().min(1, "请输入显示名称").max(100),
  bio: z.string().max(500, "简介最多 500 个字符"),
  role: z.enum(["ADMIN", "USER"]),
  status: z.enum(["ACTIVE", "SUSPENDED", "DELETED"]),
});

/** Validates the editor form and returns field errors keyed by form field. */
export function validateUserEditor(form: UserEditorForm): Record<string, string> {
  const result = userEditorSchema.safeParse(form);
  const fieldErrors: Record<string, string> = {};
  if (!result.success) {
    for (const issue of result.error.issues) fieldErrors[issue.path.join(".")] = issue.message;
  }
  if (!form.id && form.password.length < 6) fieldErrors.password = "初始密码至少 6 个字符";
  return fieldErrors;
}
