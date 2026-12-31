import type { CancellationSignal } from "@/shared/application/cancellation";
import type {
  CreateUserInput,
  UpdateUserInput,
  UserDetail,
  UserListQuery,
  UserPage,
} from "@/features/users/domain/models";

export interface UserAdminGateway {
  list(query: UserListQuery, signal?: CancellationSignal): Promise<UserPage>;
  detail(userId: string, query: Pick<UserListQuery, "page" | "pageSize" | "cursor">, signal?: CancellationSignal): Promise<UserDetail>;
  create(input: CreateUserInput): Promise<UserDetail>;
  update(userId: string, input: UpdateUserInput): Promise<UserDetail>;
  resetPassword(userId: string, expectedVersion: number, password: string, reason?: string): Promise<void>;
  delete(userId: string, expectedVersion: number, reason?: string): Promise<void>;
  restore(userId: string, expectedVersion: number, reason?: string): Promise<UserDetail>;
  revokeSession(userId: string, sessionId: string, reason?: string): Promise<void>;
}
