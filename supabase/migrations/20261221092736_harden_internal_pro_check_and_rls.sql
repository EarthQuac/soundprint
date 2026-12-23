-- Keep the Pro entitlement predicate out of the exposed public API schema.
-- The function remains SECURITY DEFINER because its table is intentionally
-- inaccessible to client roles; it is narrowly scoped to auth.uid().
ALTER FUNCTION public.current_user_has_pro() SET SCHEMA private;

-- A caller needs schema usage and function execution for the RLS policy
-- expression, but must not receive an RPC path through public or anon grants.
GRANT USAGE ON SCHEMA private TO authenticated, service_role;
REVOKE EXECUTE ON FUNCTION private.current_user_has_pro() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION private.current_user_has_pro() TO authenticated, service_role;

-- Explicit deny policies document and preserve the server-only access model.
-- These roles have no table grants; service_role retains its existing server
-- access and bypasses RLS as intended.
CREATE POLICY "deny_api_roles"
  ON private.pro_entitlements
  FOR ALL
  TO anon, authenticated
  USING (false)
  WITH CHECK (false);

CREATE POLICY "deny_api_roles"
  ON private.pro_founder_claims
  FOR ALL
  TO anon, authenticated
  USING (false)
  WITH CHECK (false);

CREATE POLICY "deny_api_roles"
  ON private.pro_founder_offer
  FOR ALL
  TO anon, authenticated
  USING (false)
  WITH CHECK (false);

CREATE POLICY "deny_api_roles"
  ON public.password_reset_rate_limits
  FOR ALL
  TO anon, authenticated
  USING (false)
  WITH CHECK (false);
