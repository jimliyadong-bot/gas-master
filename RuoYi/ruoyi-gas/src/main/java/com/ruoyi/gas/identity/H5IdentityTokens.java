package com.ruoyi.gas.identity;

import org.springframework.stereotype.Service;
import com.ruoyi.gas.h5.H5TokenService;

/** Never return JWT claims as authority; reload account, version, binding and station each time. */
@Service
public class H5IdentityTokens {
    private final H5TokenService tokens;
    private final H5IdentitySessions sessions;
    public H5IdentityTokens(H5TokenService tokens,H5IdentitySessions sessions){this.tokens=tokens;this.sessions=sessions;}
    public String login(String code){return tokens.issueIdentity(sessions.loginByCode(code));}
    public H5Identity.Principal authenticate(String token){
        var claims=tokens.verifyIdentityClaims(token);
        return sessions.refresh(claims.memberId(),claims.version());
    }
}
