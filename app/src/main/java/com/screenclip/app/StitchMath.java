package com.screenclip.app;

/**
 * 連続フレームの縦方向のずれを、正規化相互相関で 1 ピクセル単位に決めてつなぐ。
 * Android に依存しないので、スクロールを模した画像で精度を測れる。
 */
final class StitchMath {
    static final class Shift {
        final int dy;
        final int header;
        final int footer;
        final boolean unchanged;
        final boolean confident;
        final double ncc;

        Shift(int dy, int header, int footer, boolean unchanged, boolean confident, double ncc) {
            this.dy = dy;
            this.header = header;
            this.footer = footer;
            this.unchanged = unchanged;
            this.confident = confident;
            this.ncc = ncc;
        }
    }

    static final class Panorama {
        final int[] pixels;
        final int width;
        final int height;
        final int header;
        final int footer;

        Panorama(int[] pixels, int width, int height, int header, int footer) {
            this.pixels = pixels;
            this.width = width;
            this.height = height;
            this.header = header;
            this.footer = footer;
        }
    }

    private static final class Peak {
        final int dy;
        final double ncc;
        final double mad;

        Peak(int dy, double ncc, double mad) {
            this.dy = dy;
            this.ncc = ncc;
            this.mad = mad;
        }
    }

    private StitchMath() {
    }

    static Shift measure(int[] prev, int[] next, int w, int h, int btnTop, int btnBot) {
        int guessHeader = Math.max(0, h / 16);
        int guessFooter = Math.max(0, h / 20);
        Peak rough = search(prev, next, w, h, guessHeader, guessFooter, btnTop, btnBot);
        int header = guessHeader;
        int footer = guessFooter;
        if (rough.ncc >= 0.8 && rough.dy != 0) {
            header = staticRun(prev, next, w, h, rough.dy, true);
            footer = staticRun(prev, next, w, h, rough.dy, false);
            if (header + footer > h * 0.45) {
                header = guessHeader;
                footer = guessFooter;
            }
        }
        Peak fine = search(prev, next, w, h, header, footer, btnTop, btnBot);
        boolean unchanged = fine.dy == 0 && fine.ncc >= 0.97 && fine.mad <= 6;
        boolean confident = !unchanged && fine.ncc >= 0.90 && fine.mad <= 14 && fine.dy != 0;
        return new Shift(fine.dy, header, footer, unchanged, confident, fine.ncc);
    }

    /** 少し弱い重なりでも、開始ページから後ろへ足す。無関係な画面は足さない。 */
    static boolean usableJoin(Shift shift) {
        return shift.confident || (!shift.unchanged && shift.ncc >= 0.55 && shift.dy != 0);
    }

    /** フレームを順に足す。アプリもテストもこの経路を使う。 */
    static final class Session {
        private int w;
        private int h;
        private int header = -1;
        private int footer = -1;
        private int[] first;
        private int[] prev;
        private int[] content;
        private int contentH;
        private int cursor;
        private int minCursor;
        private int maxEnd;
        private boolean started;
        private boolean gap;

        boolean hasGap() {
            return gap;
        }

        void add(int[] pixels, int width, int height, boolean clean, int btnTop, int btnBot) {
            if (!started) {
                started = true;
                w = width;
                h = height;
                first = pixels;
                prev = pixels;
                header = Math.max(0, h / 16);
                footer = Math.max(0, h / 20);
                return;
            }
            Shift shift = measure(prev, pixels, w, h, btnTop, btnBot);
            if (shift.unchanged) return;
            if (!shift.confident) {
                gap = true;
                return;
            }
            if (content == null) {
                header = shift.header;
                footer = shift.footer;
                contentH = h - header - footer;
                content = copyRows(first, w, header, contentH);
                maxEnd = contentH;
            }
            int newCursor = cursor + shift.dy;
            int newEnd = newCursor + contentH;
            if (newEnd > maxEnd) {
                int add = newEnd - maxEnd;
                int src = h - footer - add;
                content = join(content, w, take(pixels, w, src, add, prev, shift.dy, btnTop, btnBot, clean));
                maxEnd = newEnd;
            }
            if (newCursor < minCursor) {
                int add = minCursor - newCursor;
                content = join(take(pixels, w, header, add, prev, shift.dy, btnTop, btnBot, clean), w, content);
                minCursor = newCursor;
            }
            cursor = newCursor;
            prev = pixels;
        }

        Panorama finish() {
            if (!started) return new Panorama(new int[0], 0, 0, 0, 0);
            if (content == null) {
                contentH = h - header - footer;
                content = copyRows(first, w, header, contentH);
            }
            int[] headerPx = copyRows(first, w, 0, header);
            int[] footerPx = copyRows(prev, w, h - footer, footer);
            int[] all = join(join(headerPx, w, content), w, footerPx);
            return new Panorama(all, w, all.length / Math.max(1, w), header, footer);
        }
    }

    static Panorama stitch(int[][] frames, int w, int h, boolean[] clean, int btnTop, int btnBot) {
        Session session = new Session();
        for (int i = 0; i < frames.length; i++) {
            session.add(frames[i], w, h, clean == null || clean[i], btnTop, btnBot);
        }
        return session.finish();
    }

    private static Peak search(int[] prev, int[] next, int w, int h,
                               int header, int footer, int btnTop, int btnBot) {
        int top = header;
        int bottom = h - footer;
        int span = bottom - top;
        if (span < 8) return new Peak(0, 0, 255);
        int tLen = Math.max(8, Math.min(48, span / 3));
        int t0 = top + Math.max(0, (span - tLen) / 2);
        if (overlaps(t0, t0 + tLen, btnTop, btnBot)) {
            t0 = btnBot + 2;
            if (t0 + tLen > bottom) t0 = Math.max(top, btnTop - tLen - 2);
        }
        if (t0 < top) t0 = top;
        if (t0 + tLen > bottom) tLen = Math.max(4, bottom - t0);
        int x0 = w / 6;
        int x1 = w - w / 6;
        int stepX = Math.max(1, (x1 - x0) / 48);
        int maxShift = Math.max(1, span * 3 / 4);
        double best = -2;
        int bestDy = 0;
        double second = -2;
        int coarse = span > 200 ? 3 : 1;
        for (int dy = -maxShift; dy <= maxShift; dy += coarse) {
            double ncc = ncc(prev, next, w, t0, tLen, dy, x0, x1, stepX, top, bottom, btnTop, btnBot);
            if (ncc > best) {
                second = best;
                best = ncc;
                bestDy = dy;
            } else if (ncc > second) {
                second = ncc;
            }
        }
        int from = Math.max(-maxShift, bestDy - coarse);
        int to = Math.min(maxShift, bestDy + coarse);
        for (int dy = from; dy <= to; dy++) {
            double ncc = ncc(prev, next, w, t0, tLen, dy, x0, x1, stepX, top, bottom, btnTop, btnBot);
            if (ncc > best) {
                second = best;
                best = ncc;
                bestDy = dy;
            }
        }
        int verified = bestDy;
        double bestMad = mad(prev, next, w, top, bottom, bestDy, x0, x1, stepX, btnTop, btnBot);
        for (int dy = bestDy - 1; dy <= bestDy + 1; dy++) {
            if (dy < -maxShift || dy > maxShift) continue;
            double m = mad(prev, next, w, top, bottom, dy, x0, x1, stepX, btnTop, btnBot);
            if (m < bestMad) {
                bestMad = m;
                verified = dy;
            }
        }
        if (second > 0.85 && best - second < 0.03 && Math.abs(bestDy) > 2 && bestMad > 4) {
            best = 0;
        }
        return new Peak(verified, best, bestMad);
    }

    /** 画面の端を全面から探す。相関の低さでは、離れているとは言わない。 */
    static final class Edge {
        final int dy;
        final boolean matched;
        final boolean apart;

        Edge(int dy, boolean matched, boolean apart) {
            this.dy = dy;
            this.matched = matched;
            this.apart = apart;
        }
    }

    /**
     * next が prev より下にあるとき、そのずれ。
     * 上端の短い帯も見るので、重なりが小さくてもずれを返す。
     * 上端と中ほどがどちらも似た場所を持たないときだけ apart。
     * 白い余白では apart にしない。
     */
    static Edge edge(int[] prev, int[] next, int w, int h) {
        if (prev == null || next == null || w < 8 || h < 40) return new Edge(0, false, false);
        int band = 8;
        int x0 = w / 8;
        int x1 = Math.max(x0 + 1, w - w / 8);
        int step = Math.max(1, (x1 - x0) / 24);
        Band top = searchBand(prev, next, w, h, 0, band, x0, x1, step);
        int midTop = Math.max(band, h / 5);
        Band mid = searchBand(prev, next, w, h, midTop, band, x0, x1, step);
        if (top.contrast < 12 && mid.contrast < 12) return new Edge(0, false, false);
        if (top.contrast >= 12 && top.mad <= 8
                && (mid.contrast < 12 || mid.mad > 14 || Math.abs(top.dy - mid.dy) <= 2)) {
            return new Edge(top.dy, true, false);
        }
        if (mid.contrast >= 12 && mid.mad <= 8 && top.mad > 14) {
            return new Edge(mid.dy, true, false);
        }
        if (top.contrast >= 12 && mid.contrast >= 12 && top.mad >= 28 && mid.mad >= 28) {
            return new Edge(0, false, true);
        }
        return new Edge(0, false, false);
    }

    /**
     * lower の下側で、upper に無い行数。
     * 行が upper のどこにも無いときは apart。白い行では apart にしない。
     */
    static Edge exclusiveBottom(int[] lower, int[] upper, int w, int h) {
        if (lower == null || upper == null || w < 8 || h < 40) return new Edge(0, false, false);
        int x0 = w / 8;
        int x1 = Math.max(x0 + 1, w - w / 8);
        int step = Math.max(1, (x1 - x0) / 16);
        int probes = 0;
        int misses = 0;
        int agree = 0;
        int dyVote = -1;
        for (int i = 1; i <= 10; i++) {
            int y = h * i / 12;
            if (y < 0 || y >= h || rowContrast(lower, w, y, x0, x1, step) < 8) continue;
            probes++;
            int found = findRow(lower, y, upper, w, h, x0, x1, step);
            if (found < 0) {
                misses++;
                continue;
            }
            int dy = found - y;
            if (dy <= 4 || dy >= h) {
                misses++;
                continue;
            }
            if (dyVote < 0) {
                dyVote = dy;
                agree = 1;
            } else if (Math.abs(dy - dyVote) <= 2) {
                agree++;
            }
        }
        if (probes >= 4 && misses == probes) return new Edge(0, false, true);
        if (agree >= 3 && dyVote > 4 && dyVote < h) return new Edge(dyVote, true, false);
        return new Edge(0, false, false);
    }

    /**
     * lower の上端が upper のどこにあるか。
     * 上端が upper に無いときだけ apart。小さい重なりでも、上端が見つかれば matched。
     */
    static Edge junction(int[] lower, int[] upper, int w, int h) {
        if (lower == null || upper == null || w < 8 || h < 40) return new Edge(0, false, false);
        int x0 = w / 8;
        int x1 = Math.max(x0 + 1, w - w / 8);
        int step = Math.max(1, (x1 - x0) / 16);
        Band line = searchBand(upper, lower, w, h, 0, 1, x0, x1, step);
        if (line.contrast < 8) line = searchBand(upper, lower, w, h, 1, 1, x0, x1, step);
        if (line.contrast < 8) return new Edge(0, false, false);
        // 255 は、同じような行が別の場所にもある。重なりの位置にはしない。
        if (line.mad >= 200) return new Edge(0, false, false);
        if (line.mad <= 8 && line.dy > 0 && line.dy < h && agrees(upper, lower, w, h, line.dy, x0, x1, step)) {
            return new Edge(line.dy, true, false);
        }
        if (line.mad >= 24) return new Edge(0, false, true);
        return new Edge(0, false, false);
    }

    /**
     * 上の画像の下端と、下の画像の上端が何行同じか。
     * 重なりが k 行なら、下の i 行目は上の (高さ - k + i) 行目と比べる。
     * 白い余白のように同じ行が続いても、その分は重なりを延ばさない。
     * 模様のある行が一つの k に揃うときだけ、その k を返す。
     */
    static int sharedRows(int[] upper, int upperH, int[] lower, int lowerH, int w) {
        if (upper == null || lower == null || w < 8 || upperH < 1 || lowerH < 1) return 0;
        int max = Math.min(upperH, lowerH);
        int step = Math.max(1, w / 24);
        int[] tally = new int[max + 1];
        voteOverlap(upper, upperH, lower, w, max, step, tally, 0, Math.min(max, 32), 1);
        if (max > 32) {
            int stride = Math.max(1, (max - 32) / 48);
            voteOverlap(upper, upperH, lower, w, max, step, tally, 32, max, stride);
        }
        int chosen = 0;
        int chosenV = 0;
        boolean tie = false;
        for (int k = 1; k <= max; k++) {
            if (tally[k] < 1 || tally[k] < chosenV) continue;
            if (!overlapRowsMatch(upper, upperH, lower, w, k, step)) continue;
            if (tally[k] == chosenV) {
                tie = true;
                continue;
            }
            chosen = k;
            chosenV = tally[k];
            tie = false;
        }
        if (tie || chosenV < 1) return 0;
        return chosen;
    }

    /** 模様のある行だけが、自分に対応する k へ票を入れる。余白の行は入れない。 */
    private static void voteOverlap(int[] upper, int upperH, int[] lower, int w, int max, int step,
                                   int[] tally, int from, int to, int stride) {
        int rowStride = Math.max(1, stride);
        for (int i = from; i < to; i += rowStride) {
            if (rowContrast(lower, w, i, 0, w, step) < 12) continue;
            int bestY = -1;
            double best = 1e9;
            double second = 1e9;
            int y0 = Math.max(0, upperH - max);
            for (int y = y0; y < upperH; y++) {
                double mad = rowMadAt(lower, i, upper, y, w, 0, w, step);
                if (mad < best) {
                    second = best;
                    best = mad;
                    bestY = y;
                } else if (mad < second) {
                    second = mad;
                }
            }
            if (bestY < 0 || best > 8 || second <= best + 4) continue;
            int k = upperH - bestY + i;
            if (k >= 1 && k <= max) tally[k]++;
        }
    }

    /** この k に対応する行が、端から端まで合うか。他の k の結果では止めない。 */
    private static boolean overlapRowsMatch(int[] upper, int upperH, int[] lower, int w,
                                           int overlap, int step) {
        int samples = Math.min(overlap, 16);
        for (int s = 0; s < samples; s++) {
            int i = samples == 1 ? 0 : s * (overlap - 1) / (samples - 1);
            int upperY = upperH - overlap + i;
            if (upperY < 0 || upperY >= upperH || i >= lower.length / Math.max(1, w)) return false;
            if (rowMadAt(upper, upperY, lower, i, w, 0, w, step) > 8) return false;
        }
        return true;
    }

    /** 先頭行のずれで、少し下の行も同じだけずれているか。繰り返す行の別位置を捨てる。 */
    private static boolean agrees(int[] upper, int[] lower, int w, int h, int dy, int x0, int x1, int step) {
        int overlap = h - dy;
        if (overlap <= 1) return false;
        int y = Math.min(overlap - 1, 8);
        if (y < 1 || y + dy >= h) return false;
        double mad = bandMad(lower, w, y, upper, w, y + dy, 1, x0, x1, step);
        return mad <= 10;
    }

    private static int rowContrast(int[] img, int w, int y, int x0, int x1, int step) {
        int min = 255;
        int max = 0;
        int row = y * w;
        for (int x = x0; x < x1; x += step) {
            int v = lum(img[row + x]);
            if (v < min) min = v;
            if (v > max) max = v;
        }
        return max - min;
    }

    private static int findRow(int[] needle, int ny, int[] hay, int w, int h, int x0, int x1, int step) {
        double best = 1e9;
        int bestY = -1;
        int coarse = Math.max(2, h / 160);
        for (int y = 0; y < h; y += coarse) {
            double mad = rowMadAt(needle, ny, hay, y, w, x0, x1, step);
            if (mad < best) {
                best = mad;
                bestY = y;
            }
        }
        if (bestY < 0 || best > 18) return -1;
        int from = Math.max(0, bestY - coarse);
        int to = Math.min(h - 1, bestY + coarse);
        for (int y = from; y <= to; y++) {
            double mad = rowMadAt(needle, ny, hay, y, w, x0, x1, step);
            if (mad < best) {
                best = mad;
                bestY = y;
            }
        }
        return best <= 10 ? bestY : -1;
    }

    private static double rowMadAt(int[] a, int ay, int[] b, int by, int w, int x0, int x1, int step) {
        int ra = ay * w;
        int rb = by * w;
        long sum = 0;
        int n = 0;
        for (int x = x0; x < x1; x += step) {
            sum += Math.abs(lum(a[ra + x]) - lum(b[rb + x]));
            n++;
        }
        return n == 0 ? 255 : sum / (double) n;
    }

    private static final class Band {
        final int dy;
        final double mad;
        final double contrast;

        Band(int dy, double mad, double contrast) {
            this.dy = dy;
            this.mad = mad;
            this.contrast = contrast;
        }
    }

    /** next の top にある帯が、prev のどこに重なるか。 */
    private static Band searchBand(int[] prev, int[] next, int w, int h, int top, int band,
                                   int x0, int x1, int step) {
        if (top < 0 || top + band >= h) return new Band(0, 255, 0);
        double spread = contrast(next, w, top, band, x0, x1, step);
        if (spread < 12) return new Band(0, 255, spread);
        double best = 1e9;
        double second = 1e9;
        int bestDy = 0;
        int secondDy = 0;
        int last = h - top - band;
        for (int dy = 1; dy <= last; dy++) {
            double mad = bandMad(next, w, top, prev, w, top + dy, band, x0, x1, step);
            if (mad < best) {
                second = best;
                secondDy = bestDy;
                best = mad;
                bestDy = dy;
            } else if (mad < second) {
                second = mad;
                secondDy = dy;
            }
        }
        if (second <= 12 && Math.abs(secondDy - bestDy) > 2) return new Band(0, 255, spread);
        return new Band(bestDy, best, spread);
    }

    private static double contrast(int[] img, int w, int y, int band, int x0, int x1, int step) {
        int min = 255;
        int max = 0;
        for (int r = 0; r < band; r++) {
            int row = y + r;
            if (row < 0 || row >= img.length / w) continue;
            for (int x = x0; x < x1; x += step) {
                int v = lum(img[row * w + x]);
                if (v < min) min = v;
                if (v > max) max = v;
            }
        }
        return max - min;
    }

    private static double bandMad(int[] a, int aw, int ay, int[] b, int bw, int by, int band,
                                  int x0, int x1, int step) {
        int ha = a.length / aw;
        int hb = b.length / bw;
        long sum = 0;
        int n = 0;
        for (int r = 0; r < band; r++) {
            int ya = ay + r;
            int yb = by + r;
            if (ya < 0 || yb < 0 || ya >= ha || yb >= hb) return 255;
            for (int x = x0; x < x1; x += step) {
                sum += Math.abs(lum(a[ya * aw + x]) - lum(b[yb * bw + x]));
                n++;
            }
        }
        return n == 0 ? 255 : sum / (double) n;
    }

    /** 上端または下端から、スクロールしても位置が変わらない行。 */
    private static int staticRun(int[] prev, int[] next, int w, int h, int dy, boolean top) {
        int max = h / 5;
        int matched = 0;
        for (int i = 0; i < max; i++) {
            int y = top ? i : h - 1 - i;
            double same = rowMad(prev, next, w, y, y);
            double moved = rowMad(prev, next, w, y, y - dy);
            if (same > 10 || moved < same) break;
            matched++;
        }
        return matched;
    }

    private static double ncc(int[] prev, int[] next, int w, int t0, int tLen, int dy,
                              int x0, int x1, int stepX, int top, int bottom, int btnTop, int btnBot) {
        double sumA = 0, sumB = 0, sumAA = 0, sumBB = 0, sumAB = 0;
        int n = 0;
        for (int r = 0; r < tLen; r++) {
            int ya = t0 + r;
            int yb = ya - dy;
            if (ya < top || ya >= bottom || yb < top || yb >= bottom) continue;
            if (overlaps(ya, ya + 1, btnTop, btnBot) || overlaps(yb, yb + 1, btnTop, btnBot)) continue;
            for (int x = x0; x < x1; x += stepX) {
                int a = lum(prev[ya * w + x]);
                int b = lum(next[yb * w + x]);
                sumA += a;
                sumB += b;
                sumAA += a * (double) a;
                sumBB += b * (double) b;
                sumAB += a * (double) b;
                n++;
            }
        }
        if (n < 48) return -2;
        double num = sumAB - sumA * sumB / n;
        double va = sumAA - sumA * sumA / n;
        double vb = sumBB - sumB * sumB / n;
        if (va <= 1e-3 || vb <= 1e-3) return 0;
        return num / Math.sqrt(va * vb);
    }

    private static double mad(int[] prev, int[] next, int w, int top, int bottom, int dy,
                              int x0, int x1, int stepX, int btnTop, int btnBot) {
        long sum = 0;
        int n = 0;
        int y0 = top;
        int y1 = bottom;
        if (dy > 0) y1 = bottom - dy;
        else if (dy < 0) y0 = top - dy;
        for (int y = y0; y < y1; y += 2) {
            int ya = y + dy;
            if (overlaps(y, y + 1, btnTop, btnBot) || overlaps(ya, ya + 1, btnTop, btnBot)) continue;
            for (int x = x0; x < x1; x += stepX) {
                sum += Math.abs(lum(prev[ya * w + x]) - lum(next[y * w + x]));
                n++;
            }
        }
        return n == 0 ? 255 : sum / (double) n;
    }

    private static double rowMad(int[] a, int[] b, int w, int ya, int yb) {
        if (ya < 0 || yb < 0 || ya * w >= a.length || yb * w >= b.length) return 255;
        long sum = 0;
        int step = Math.max(1, w / 32);
        int n = 0;
        for (int x = 0; x < w; x += step) {
            sum += Math.abs(lum(a[ya * w + x]) - lum(b[yb * w + x]));
            n++;
        }
        return n == 0 ? 255 : sum / (double) n;
    }

    private static int[] take(int[] src, int w, int y, int rows, int[] fallback, int dy,
                              int btnTop, int btnBot, boolean clean) {
        int[] out = new int[rows * w];
        for (int r = 0; r < rows; r++) {
            int sy = y + r;
            boolean blocked = !clean && overlaps(sy, sy + 1, btnTop, btnBot);
            int fromY = sy;
            int[] from = src;
            if (blocked) {
                int alt = sy + dy;
                if (fallback != null && alt >= 0 && (alt + 1) * w <= fallback.length
                        && !overlaps(alt, alt + 1, btnTop, btnBot)) {
                    from = fallback;
                    fromY = alt;
                }
            }
            System.arraycopy(from, fromY * w, out, r * w, w);
        }
        return out;
    }

    private static int[] copyRows(int[] src, int w, int y, int rows) {
        if (rows <= 0) return new int[0];
        int[] out = new int[rows * w];
        System.arraycopy(src, y * w, out, 0, rows * w);
        return out;
    }

    private static int[] join(int[] a, int w, int[] b) {
        if (a.length == 0) return b;
        if (b.length == 0) return a;
        int[] out = new int[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static boolean overlaps(int y0, int y1, int top, int bot) {
        return bot > top && y1 > top && y0 < bot;
    }

    private static int lum(int p) {
        return (((p >> 16) & 255) * 3 + ((p >> 8) & 255) * 6 + (p & 255)) / 10;
    }

    /**
     * フレームを1枚ずつ足し、縦長の結果だけを RGB565 で持つ。
     * 全フレームの ARGB は持たない。上限を超えたら、そこまでを確定して打ち切る。
     */
    static final class Tape {
        static final int MAX_PIXELS = 48_000_000;
        private final int maxPixels;
        private final java.util.ArrayDeque<short[]> strips = new java.util.ArrayDeque<>();
        private int w;
        private int h;
        private int header = -1;
        private int footer = -1;
        private int[] first;
        private int[] prev;
        private int contentH;
        private int rowCount;
        private int pixelsUsed;
        private int cursor;
        private int minCursor;
        private int maxEnd;
        private int frames;
        private boolean started;
        private boolean contentReady;
        private boolean gap;
        private boolean capped;

        Tape() {
            this(MAX_PIXELS);
        }

        Tape(int maxPixels) {
            this.maxPixels = Math.max(1, maxPixels);
        }

        boolean started() {
            return started;
        }

        boolean hasGap() {
            return gap;
        }

        boolean capped() {
            return capped;
        }

        void markCapped() {
            capped = true;
        }

        int frames() {
            return frames;
        }

        int width() {
            return w;
        }

        int frameH() {
            return h;
        }

        int panoramaHeight() {
            if (!started) return 0;
            int contentRows = contentReady ? rowCount : Math.max(0, h - header - footer);
            return header + contentRows + footer;
        }

        void add(int[] pixels, int width, int height, boolean clean, int btnTop, int btnBot) {
            frames++;
            if (!started) {
                started = true;
                w = width;
                h = height;
                first = pixels;
                prev = pixels;
                header = Math.max(0, h / 16);
                footer = Math.max(0, h / 20);
                return;
            }
            if (capped) return;
            if (width != w || height != h) {
                gap = true;
                return;
            }
            Shift shift = measure(prev, pixels, w, h, btnTop, btnBot);
            if (shift.unchanged) return;
            if (!usableJoin(shift)) {
                // この1枚が始まっても、直前のページとの比較は残す。開始ページを捨てない。
                return;
            }
            if (!contentReady) {
                header = shift.header;
                footer = shift.footer;
                contentH = h - header - footer;
                if (contentH < 1) {
                    gap = true;
                    return;
                }
                appendArgb(first, header, contentH);
                contentReady = true;
                maxEnd = rowCount;
                if (capped) return;
            }
            int newCursor = cursor + shift.dy;
            int newEnd = newCursor + contentH;
            if (newEnd > maxEnd) {
                int add = newEnd - maxEnd;
                int src = h - footer - add;
                if (src < 0 || add > h) {
                    return;
                }
                int[] slice = take(pixels, w, src, add, prev, shift.dy, btnTop, btnBot, clean);
                appendArgb(slice, 0, add);
                maxEnd = newEnd;
                if (capped) return;
            }
            if (newCursor < minCursor) {
                int add = minCursor - newCursor;
                if (add > h) {
                    return;
                }
                int[] slice = take(pixels, w, header, add, prev, shift.dy, btnTop, btnBot, clean);
                prependArgb(slice, 0, add);
                minCursor = newCursor;
            }
            cursor = newCursor;
            prev = pixels;
        }

        /** パノラマの [top, bottom) を RGB565 で返す。 */
        short[] crop(int top, int bottom) {
            int ph = panoramaHeight();
            if (ph <= 0 || w <= 0) return new short[0];
            if (top < 0) top = 0;
            if (bottom > ph) bottom = ph;
            if (bottom <= top) bottom = Math.min(ph, top + 1);
            int n = bottom - top;
            short[] out = new short[n * w];
            int contentRows = contentReady ? rowCount : Math.max(0, h - header - footer);
            int footerStart = header + contentRows;
            int stripRow = 0;
            java.util.Iterator<short[]> it = strips.iterator();
            short[] strip = it.hasNext() ? it.next() : null;
            int stripRows = strip == null ? 0 : strip.length / Math.max(1, w);
            int stripPos = 0;
            for (int r = 0; r < n; r++) {
                int row = top + r;
                int dest = r * w;
                if (row < header) {
                    packRow(first, row, out, dest);
                } else if (row >= footerStart) {
                    packRow(prev, (h - footer) + (row - footerStart), out, dest);
                } else if (!contentReady) {
                    packRow(first, header + (row - header), out, dest);
                } else {
                    int want = row - header;
                    while (strip != null && stripRows > 0 && stripRow + stripRows <= want) {
                        stripRow += stripRows;
                        strip = it.hasNext() ? it.next() : null;
                        stripRows = strip == null ? 0 : strip.length / w;
                        stripPos = 0;
                    }
                    if (strip == null) continue;
                    stripPos = want - stripRow;
                    System.arraycopy(strip, stripPos * w, out, dest, w);
                }
            }
            return out;
        }

        private void appendArgb(int[] src, int y, int rows) {
            rows = fit(rows);
            if (rows <= 0) return;
            short[] packed = new short[rows * w];
            for (int r = 0; r < rows; r++) packRow(src, y + r, packed, r * w);
            strips.addLast(packed);
            rowCount += rows;
            pixelsUsed += rows * w;
        }

        private void prependArgb(int[] src, int y, int rows) {
            rows = fit(rows);
            if (rows <= 0) return;
            short[] packed = new short[rows * w];
            for (int r = 0; r < rows; r++) packRow(src, y + r, packed, r * w);
            strips.addFirst(packed);
            rowCount += rows;
            pixelsUsed += rows * w;
        }

        private int fit(int rows) {
            long room = maxPixels - pixelsUsed - (long) h * w;
            if (room <= 0) {
                capped = true;
                return 0;
            }
            int allow = (int) Math.min(rows, room / Math.max(1, w));
            if (allow < rows) capped = true;
            return Math.max(0, allow);
        }

        private void packRow(int[] src, int y, short[] dest, int destPos) {
            if (src == null || y < 0 || destPos < 0 || destPos + w > dest.length) return;
            int base = y * w;
            if (base < 0 || base + w > src.length) return;
            for (int x = 0; x < w; x++) dest[destPos + x] = pack(src[base + x]);
        }

        private static short pack(int p) {
            int r = (p >> 16) & 255;
            int g = (p >> 8) & 255;
            int b = p & 255;
            return (short) (((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
        }
    }
}
