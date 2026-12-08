package com.ruoyi.gas.identity;
/** Fresh backend grants; intersection of each granting role's ALL/OWN_DEPT scope. */
public interface H5IdentityAuthorizer {
    H5Identity.Authorization require(String... operations);
}
