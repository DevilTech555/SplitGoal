
impl SplitGoalPolicy {
    pub fn from_env() -> Self {
        use crate::config::get_env_list;
        Self {
            audiences: get_env_list("SPLITGOAL_JWT_AUDIENCE", &[SERVICE_SPLITGOAL, SERVICE_AUTH]),
            scopes: get_env_list("SPLITGOAL_JWT_SCOPE", &["profile:read", "profile:write"]),
        }
    }
}

/// Builds the verifier from `JWT_PUBLIC_KEY_PEM` (PEM, bare base64 SPKI, or
/// `\n`-escaped single line). `Ok(None)` means the variable is unset: the server
/// runs with enforcement off. An *invalid* key is a hard error — setting the