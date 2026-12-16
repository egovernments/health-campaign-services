import { logger } from "./logger";

interface CampaignDetailsWithAdditionalDetails {
    id?: string;
    additionalDetails?: Record<string, unknown> | null;
}

/** Forces isUnifiedCampaign=true (except microplan campaigns) because workbench UI sends false on the first child-campaign draft, which skips the unified-console generation and triggers legacy templates. */
export function enforceUnifiedCampaignFlag(campaignDetails: CampaignDetailsWithAdditionalDetails | undefined): void {
    if (!campaignDetails) return;
    const additionalDetails = campaignDetails.additionalDetails ?? {};
    if (additionalDetails.source === "microplan") return;
    if (additionalDetails.isUnifiedCampaign !== true) {
        logger.info(`Overriding isUnifiedCampaign=${String(additionalDetails.isUnifiedCampaign)} to true for campaign ${campaignDetails.id ?? "new"}`);
    }
    campaignDetails.additionalDetails = { ...additionalDetails, isUnifiedCampaign: true };
}
