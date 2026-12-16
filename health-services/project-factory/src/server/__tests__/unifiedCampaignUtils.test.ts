jest.mock('../utils/logger', () => ({
    logger: { info: jest.fn(), error: jest.fn(), warn: jest.fn(), debug: jest.fn() },
}));

import { enforceUnifiedCampaignFlag } from '../utils/unifiedCampaignUtils';
import { logger } from '../utils/logger';

describe('enforceUnifiedCampaignFlag', () => {
    afterEach(() => jest.clearAllMocks());

    it('overrides false sent by the UI to true', () => {
        const campaign = { id: 'c1', additionalDetails: { isUnifiedCampaign: false, key: 2 } };
        enforceUnifiedCampaignFlag(campaign);
        expect(campaign.additionalDetails).toEqual({ isUnifiedCampaign: true, key: 2 });
        expect(jest.mocked(logger.info)).toHaveBeenCalledTimes(1);
    });

    it('sets true when the flag is missing', () => {
        const campaign: { additionalDetails?: Record<string, unknown> } = { additionalDetails: { key: 1 } };
        enforceUnifiedCampaignFlag(campaign);
        expect(campaign.additionalDetails?.isUnifiedCampaign).toBe(true);
    });

    it('creates additionalDetails when absent', () => {
        const campaign: { additionalDetails?: Record<string, unknown> } = {};
        enforceUnifiedCampaignFlag(campaign);
        expect(campaign.additionalDetails).toEqual({ isUnifiedCampaign: true });
    });

    it('does not log when already true', () => {
        const campaign = { additionalDetails: { isUnifiedCampaign: true } };
        enforceUnifiedCampaignFlag(campaign);
        expect(campaign.additionalDetails.isUnifiedCampaign).toBe(true);
        expect(jest.mocked(logger.info)).not.toHaveBeenCalled();
    });

    it('leaves microplan campaigns unchanged', () => {
        const campaign = { additionalDetails: { source: 'microplan', isUnifiedCampaign: false } };
        enforceUnifiedCampaignFlag(campaign);
        expect(campaign.additionalDetails.isUnifiedCampaign).toBe(false);
    });

    it('ignores undefined campaign details', () => {
        expect(() => enforceUnifiedCampaignFlag(undefined)).not.toThrow();
    });
});
