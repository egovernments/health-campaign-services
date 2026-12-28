import config from "../config";

/** Normalises a generated resource's locality into the key that scopes reuse and expiry; locality-less types resolve to null so their behaviour is unchanged. */
export const localityKeyOf = (resource: any): string | null => {
    const raw = (resource?.additionalDetails as Record<string, unknown> | undefined)?.localityCode;
    const code = typeof raw === "string" ? raw.trim() : "";
    return code ? code : null;
};

export const isSameReuseScope = (resource: any, type: string, localityKey: string | null, userUuid: string): boolean => {
    const campaignWide = (config.generatedResource?.campaignWideTypes ?? []).includes(type);
    if (!campaignWide && localityKeyOf(resource) !== localityKey) return false;
    const perUser = (config.generatedResource?.reusePerUserTypes ?? []).includes(type);
    if (perUser && resource?.auditDetails?.createdBy !== userUuid) return false;
    return true;
};
