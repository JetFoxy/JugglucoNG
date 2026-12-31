/*      This file is part of Juggluco, an Android app to receive and display         */
/*      glucose values from Freestyle Libre 2 and 3 sensors.                         */
/*                                                                                   */
/*      Copyright (C) 2021 Jaap Korthals Altes <jaapkorthalsaltes@gmail.com>         */
/*                                                                                   */
/*      Juggluco is free software: you can redistribute it and/or modify             */
/*      it under the terms of the GNU General Public License as published            */
/*      by the Free Software Foundation, either version 3 of the License, or         */
/*      (at your option) any later version.                                          */
/*                                                                                   */
/*      Juggluco is distributed in the hope that it will be useful, but              */
/*      WITHOUT ANY WARRANTY; without even the implied warranty of                   */
/*      MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.                         */
/*      See the GNU General Public License for more details.                         */
/*                                                                                   */
/*      You should have received a copy of the GNU General Public License            */
/*      along with Juggluco. If not, see <https://www.gnu.org/licenses/>.            */
/*                                                                                   */
/*      Fri Jan 27 15:32:56 CET 2023                                                 */


package tk.glucodata;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

class UseWifi {
    private static UseWifi current;
    private static final String LOG_ID = "UseWifi";
    private final ConnectivityManager connectivity = (ConnectivityManager)
            Applic.app.getSystemService(Context.CONNECTIVITY_SERVICE);

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) {
            synchronized (UseWifi.class) {
                if (current != UseWifi.this) return;
                connectivity.bindProcessToNetwork(network);
            }
            Natives.resetnetwork();
            Applic.wakemirrors();
        }
    };

    static synchronized void usewifi() {
        if (!Applic.isWearable || current != null) return;
        // Startup and the companion START message can both get here. One outstanding
        // request is enough; Android notifies us when a matching network is available.
        // Never open Settings over whatever the person is doing on the watch.
        current = new UseWifi();
        try {
            current.connectivity.requestNetwork(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), current.callback);
        } catch (RuntimeException e) {
            current = null;
            Log.stack(LOG_ID, "requestNetwork", e);
        }
    }

    static synchronized void stopusewifi() {
        if (current == null) return;
        UseWifi stopping = current;
        current = null;
        try {
            stopping.connectivity.bindProcessToNetwork(null);
        } catch (RuntimeException e) {
            Log.stack(LOG_ID, "unbind", e);
        }
        try {
            stopping.connectivity.unregisterNetworkCallback(stopping.callback);
        } catch (RuntimeException e) {
            Log.stack(LOG_ID, "unregisterNetworkCallback", e);
        }
    }
}
