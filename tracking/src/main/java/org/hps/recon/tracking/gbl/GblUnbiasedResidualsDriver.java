package org.hps.recon.tracking.gbl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.hps.recon.tracking.TrackResidualsData;
import org.hps.recon.tracking.TrackUtils;
import org.lcsim.event.EventHeader;
import org.lcsim.event.GenericObject;
import org.lcsim.event.LCRelation;
import org.lcsim.event.Track;
import org.lcsim.event.base.BaseLCRelation;
import org.lcsim.geometry.Detector;
import org.lcsim.util.Driver;

/**
 * Adds the GBL unbiased residuals (GblUnbiasedResiduals) of each Kalman track to an existing recon event, from the
 * stored KFGBLStripClusterData and Kalman kinks; no pattern recognition. Same output as KalmanPatRecDriver with
 * addGblResiduals. Needs a recon written with the strip data and kinks (not pass5_v9).
 */
public class GblUnbiasedResidualsDriver extends Driver {

    private String trackCollectionName = "KalmanFullTracks";
    private String stripRelationsName = "KFGBLStripClusterDataRelations";
    private String xKinkRelationsName = "KFXKinkRelations";
    private String zKinkRelationsName = "KFZKinkRelations";
    private String outputCollectionName = "KFGblUnbiasRes";
    private double bfac;
    private int nTracks = 0, nNoStrips = 0, nFailed = 0;

    public void setTrackCollectionName(String input) {
        trackCollectionName = input;
    }

    public void setOutputCollectionName(String input) {
        outputCollectionName = input;
    }

    @Override
    protected void detectorChanged(Detector detector) {
        bfac = org.lcsim.constants.Constants.fieldConversion * Math.abs(TrackUtils.getBField(detector).magnitude());
    }

    @Override
    protected void endOfData() {
        System.out.format("GblUnbiasedResidualsDriver: tracks %d, without strip data %d, with a failed fit or hit %d%n",
                nTracks, nNoStrips, nFailed);
    }

    // track -> (millepede ID -> kink) from a kink relation (data -> track; last int is the volume)
    private static Map<Track, Map<Integer, Double>> kinks(List<LCRelation> rels) {
        Map<Track, Map<Integer, Double>> m = new HashMap<Track, Map<Integer, Double>>();
        for (LCRelation r : rels) {
            GenericObject g = (GenericObject) r.getFrom();
            Map<Integer, Double> k = new HashMap<Integer, Double>();
            for (int i = 0; i < g.getNInt() - 1 && i < g.getNDouble(); i++) k.put(g.getIntVal(i), g.getDoubleVal(i));
            m.put((Track) r.getTo(), k);
        }
        return m;
    }

    @Override
    protected void process(EventHeader event) {
        if (!event.hasCollection(Track.class, trackCollectionName)) return;
        if (event.hasCollection(TrackResidualsData.class, outputCollectionName))
            throw new RuntimeException("GblUnbiasedResidualsDriver: " + outputCollectionName + " already in the event");
        List<Track> tracks = event.get(Track.class, trackCollectionName);
        Map<Track, List<GBLStripClusterData>> strips = new HashMap<Track, List<GBLStripClusterData>>();
        if (event.hasCollection(LCRelation.class, stripRelationsName))
            for (LCRelation r : event.get(LCRelation.class, stripRelationsName))   // track -> strip data
                strips.computeIfAbsent((Track) r.getFrom(), t -> new ArrayList<GBLStripClusterData>())
                        .add(new GBLStripClusterData((GenericObject) r.getTo()));
        Map<Track, Map<Integer, Double>> phiK = event.hasCollection(LCRelation.class, xKinkRelationsName)
                ? kinks(event.get(LCRelation.class, xKinkRelationsName)) : new HashMap<Track, Map<Integer, Double>>();
        Map<Track, Map<Integer, Double>> lamK = event.hasCollection(LCRelation.class, zKinkRelationsName)
                ? kinks(event.get(LCRelation.class, zKinkRelationsName)) : new HashMap<Track, Map<Integer, Double>>();

        List<TrackResidualsData> out = new ArrayList<TrackResidualsData>();
        List<LCRelation> rels = new ArrayList<LCRelation>();
        for (Track trk : tracks) {
            nTracks++;
            List<GBLStripClusterData> s = strips.get(trk);
            if (s == null) {
                nNoStrips++;
                continue;
            }
            Collections.sort(s, KalmanToGBLDriver.arcLComparator);
            Map<Integer, double[]> res = GblUnbiasedResiduals.compute(s,
                    phiK.getOrDefault(trk, new HashMap<Integer, Double>()),
                    lamK.getOrDefault(trk, new HashMap<Integer, Double>()), bfac);
            if (GblUnbiasedResiduals.anyFailed(res)) nFailed++;
            int volume = trk.getTrackStates().get(0).getTanLambda() < 0 ? 1 : 0;   // as KalmanPatRecDriver
            TrackResidualsData d = GblUnbiasedResiduals.toResidualsData(volume, res);
            out.add(d);
            rels.add(new BaseLCRelation(d, trk));
        }
        event.put(outputCollectionName, out, TrackResidualsData.class, 0);
        event.put(outputCollectionName + "Relations", rels, LCRelation.class, 0);
    }
}
