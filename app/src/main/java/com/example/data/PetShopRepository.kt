package com.example.data

import com.example.model.CartItem
import com.example.model.Product
import com.example.model.ReceiptItemSummary
import com.example.model.RecentTransactionSummary
import com.example.model.SaleTransaction
import com.example.model.TodaySalesSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class PetShopRepository {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val textPlainMediaType = "text/plain; charset=utf-8".toMediaType()

    suspend fun fetchProducts(url: String): Result<List<Product>> = withContext(Dispatchers.IO) {
        if (url.isBlank()) {
            return@withContext Result.success(SampleCatalog.defaultProducts)
        }

        try {
            val fullUrl = if (url.contains("?")) "$url&action=products" else "$url?action=products"
            val request = Request.Builder()
                .url(fullUrl)
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IOException("Server merespons kode: ${response.code}"))
                }

                val bodyString = response.body?.string().orEmpty()
                if (bodyString.isBlank()) {
                    return@withContext Result.failure(IOException("Respons kosong dari Google Spreadsheet"))
                }

                val json = JSONObject(bodyString)
                if (!json.optBoolean("success", false)) {
                    val msg = json.optString("message", "Gagal memuat produk dari spreadsheet")
                    return@withContext Result.failure(IOException(msg))
                }

                val productsArray = json.optJSONArray("products") ?: JSONArray()
                val list = mutableListOf<Product>()
                for (i in 0 until productsArray.length()) {
                    val pObj = productsArray.getJSONObject(i)
                    val catName = pObj.optString("kategori", "Lainnya")
                    val rawNama = pObj.optString("namaProduk", "")
                    
                    // Sanitasi nama produk: ganti Zak/zak dengan Karung/karung
                    val nama = rawNama
                        .replace(Regex("(?i)\\b1\\s*Zak\\b"), "1 Karung")
                        .replace(Regex("(?i)\\bZak\\b"), "Karung")

                    val rawSatuan = pObj.optString("satuan", "pcs").trim().lowercase()
                    val isKarung = rawSatuan == "zak" || rawSatuan == "karung" || rawSatuan == "sak" ||
                            nama.contains("karung", ignoreCase = true) || nama.contains("zak", ignoreCase = true)

                    // Aturan: Yang karung dijual per kg, selain itu otomatis pcs
                    val satuan = if (isKarung) "kg" else "pcs"
                    val satuanAsli = if (isKarung) "karung" else "pcs"
                    val hargaJual = pObj.optDouble("hargaJual", 0.0)
                    val hargaBeli = pObj.optDouble("hargaBeli", 0.0)
                    val belumDiisi = pObj.optBoolean("hargaBelumDiisi", hargaJual <= 0)
                    val catatan = pObj.optString("catatan", "")
                        .replace(Regex("(?i)\\bzak\\b"), "karung")

                    if (nama.isNotBlank()) {
                        list.add(
                            Product(
                                id = pObj.optString("id", "${catName}_$i"),
                                kategori = catName,
                                namaProduk = nama,
                                satuan = satuan,
                                satuanAsli = satuanAsli,
                                hargaJual = hargaJual,
                                hargaBeli = hargaBeli,
                                hargaBelumDiisi = belumDiisi,
                                catatan = catatan
                            )
                        )
                    }
                }

                if (list.isEmpty()) {
                    // Spreadsheet berstatus bersih / kosong (siap diisi oleh pengguna)
                    Result.success(emptyList())
                } else {
                    Result.success(list)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun submitSale(url: String, transaction: SaleTransaction): Result<String> = withContext(Dispatchers.IO) {
        if (url.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("URL Google Apps Script belum diisi di Pengaturan! Buka menu Pengaturan untuk menempelkan URL.")
            )
        }

        try {
            val root = JSONObject()
            root.put("action", "sale")
            root.put("receiptNumber", transaction.receiptNumber)
            root.put("customerName", transaction.customerName)
            root.put("paymentMethod", transaction.paymentMethod)
            root.put("paidAmount", transaction.paidAmount)
            root.put("changeAmount", transaction.changeAmount)
            root.put("totalAmount", transaction.totalAmount)

            // Ringkasan untuk format 6 kolom spreadsheet sederhana
            val totalQuantity = transaction.items.sumOf { it.quantity }
            val productSummary = transaction.items.joinToString(", ") { item ->
                val formattedQty = if (item.quantity % 1.0 == 0.0) item.quantity.toInt().toString() else item.quantity.toString()
                "${item.product.namaProduk} ($formattedQty ${item.product.satuan})"
            }
            root.put("productNamesSummary", productSummary)
            root.put("totalItems", totalQuantity)

            val itemsArray = JSONArray()
            transaction.items.forEach { cartItem ->
                val itemObj = JSONObject()
                itemObj.put("kategori", cartItem.product.kategori)
                itemObj.put("namaProduk", cartItem.product.namaProduk)
                itemObj.put("satuan", cartItem.product.satuan)
                itemObj.put("jumlah", cartItem.quantity)
                itemObj.put("hargaJual", cartItem.customUnitPrice)
                itemsArray.put(itemObj)
            }
            root.put("items", itemsArray)

            val requestBody = root.toString().toRequestBody(textPlainMediaType)
            val fullUrl = if (url.contains("?")) "$url&action=sale" else "$url?action=sale"

            val request = Request.Builder()
                .url(fullUrl)
                .post(requestBody)
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IOException("Server error HTTP ${response.code}"))
                }

                val bodyString = response.body?.string().orEmpty()
                val json = JSONObject(bodyString)
                if (!json.optBoolean("success", false)) {
                    val msg = json.optString("message", "Gagal menyimpan ke Google Spreadsheet")
                    return@withContext Result.failure(IOException(msg))
                }

                val returnedReceipt = json.optString("receiptNumber", transaction.receiptNumber)
                Result.success(returnedReceipt)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun adjustBalance(
        url: String, 
        newBalance: Double, 
        mutationType: String = "set",
        amount: Double = 0.0,
        reason: String = "Penyesuaian Manual"
    ): Result<Double> = withContext(Dispatchers.IO) {
        if (url.isBlank()) {
            return@withContext Result.failure(IllegalStateException("URL Google Apps Script belum diisi"))
        }

        try {
            val root = JSONObject()
            root.put("action", "adjust_balance")
            root.put("mutationType", mutationType)
            root.put("amount", amount)
            root.put("newBalance", newBalance)
            root.put("reason", reason)

            val requestBody = root.toString().toRequestBody(textPlainMediaType)
            val fullUrl = if (url.contains("?")) "$url&action=adjust_balance" else "$url?action=adjust_balance"

            val request = Request.Builder()
                .url(fullUrl)
                .post(requestBody)
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IOException("Server error HTTP ${response.code}"))
                }

                val bodyString = response.body?.string().orEmpty()
                val json = JSONObject(bodyString)
                if (!json.optBoolean("success", false)) {
                    val msg = json.optString("message", "Gagal memperbarui saldo di Google Spreadsheet")
                    return@withContext Result.failure(IOException(msg))
                }

                val returnedBalance = json.optDouble("balance", newBalance)
                Result.success(returnedBalance)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchRecentSales(url: String): Result<Triple<TodaySalesSummary, List<RecentTransactionSummary>, Double>> = withContext(Dispatchers.IO) {
        if (url.isBlank()) {
            return@withContext Result.success(
                Triple(
                    TodaySalesSummary(todayTotal = 0.0, todayCount = 0),
                    emptyList(),
                    0.0
                )
            )
        }

        try {
            val fullUrl = if (url.contains("?")) "$url&action=recent&all=1" else "$url?action=recent&all=1"
            val request = Request.Builder()
                .url(fullUrl)
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IOException("Server HTTP ${response.code}"))
                }

                val bodyString = response.body?.string().orEmpty()
                val json = JSONObject(bodyString)
                if (!json.optBoolean("success", false)) {
                    return@withContext Result.failure(IOException(json.optString("message", "Gagal memuat riwayat")))
                }

                val todayTotal = json.optDouble("todayTotal", 0.0)
                val todayCount = json.optInt("todayCount", 0)
                val currentBalance = json.optDouble("currentBalance", 0.0)
                val todaySummary = TodaySalesSummary(todayTotal, todayCount)

                val recentList = mutableListOf<RecentTransactionSummary>()
                val recentsArray = json.optJSONArray("recentTransactions") ?: JSONArray()
                for (i in 0 until recentsArray.length()) {
                    val txObj = recentsArray.getJSONObject(i)
                    val itemsArr = txObj.optJSONArray("items") ?: JSONArray()
                    val items = mutableListOf<ReceiptItemSummary>()
                    for (j in 0 until itemsArr.length()) {
                        val itm = itemsArr.getJSONObject(j)
                        items.add(
                            ReceiptItemSummary(
                                kategori = itm.optString("kategori", "-"),
                                namaProduk = itm.optString("namaProduk", "-"),
                                satuan = itm.optString("satuan", "pcs"),
                                jumlah = itm.optDouble("jumlah", 1.0),
                                hargaJual = itm.optDouble("hargaJual", 0.0),
                                subtotal = itm.optDouble("subtotal", 0.0)
                            )
                        )
                    }

                    val totalVal = txObj.optDouble("total", 0.0)
                    val firstSummary = items.firstOrNull()?.namaProduk.orEmpty()
                    val rawTipe = txObj.optString("tipeMutasi", "")
                    val resolvedTipe = when {
                        rawTipe.isNotBlank() && !(totalVal == 0.0 && firstSummary.contains("saldo awal", ignoreCase = true)) -> rawTipe
                        totalVal == 0.0 && firstSummary.contains("saldo awal", ignoreCase = true) -> "sistem"
                        else -> "masuk"
                    }
                    val parsedSaldo = if (txObj.has("saldoAkhir") && !txObj.isNull("saldoAkhir")) {
                        txObj.optDouble("saldoAkhir")
                    } else null

                    recentList.add(
                        RecentTransactionSummary(
                            noStruk = txObj.optString("noStruk", "-"),
                            tanggal = txObj.optString("tanggal", "-"),
                            jam = txObj.optString("jam", "-"),
                            namaPembeli = txObj.optString("namaPembeli", "-"),
                            metodeBayar = txObj.optString("metodeBayar", "Tunai"),
                            total = totalVal,
                            bayar = txObj.optDouble("bayar", 0.0),
                            kembalian = txObj.optDouble("kembalian", 0.0),
                            items = items,
                            tipeMutasi = resolvedTipe,
                            saldoAkhir = parsedSaldo
                        )
                    )
                }

                Result.success(Triple(todaySummary, recentList, currentBalance))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateProductPrice(url: String, product: Product, newSellingPrice: Double): Result<Unit> = withContext(Dispatchers.IO) {
        if (url.isBlank()) {
            return@withContext Result.success(Unit) // Offline / local only
        }

        try {
            val root = JSONObject()
            root.put("action", "update_product_price")
            root.put("id", product.id)
            root.put("kategori", product.kategori)
            root.put("namaProduk", product.namaProduk)
            root.put("hargaJual", newSellingPrice)

            val requestBody = root.toString().toRequestBody(textPlainMediaType)
            val fullUrl = if (url.contains("?")) "$url&action=update_product_price" else "$url?action=update_product_price"

            val request = Request.Builder()
                .url(fullUrl)
                .post(requestBody)
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IOException("Server error HTTP ${response.code}"))
                }
                val bodyString = response.body?.string().orEmpty()
                val json = JSONObject(bodyString)
                if (!json.optBoolean("success", false)) {
                    val msg = json.optString("message", "Gagal memperbarui harga di spreadsheet")
                    return@withContext Result.failure(IOException(msg))
                }
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun addProduct(url: String, product: Product): Result<String> = withContext(Dispatchers.IO) {
        if (url.isBlank()) {
            return@withContext Result.success(product.id) // Offline / local only
        }

        try {
            val root = JSONObject()
            root.put("action", "add_product")
            root.put("kategori", product.kategori)
            root.put("namaProduk", product.namaProduk)
            root.put("satuan", product.satuanAsli.ifBlank { product.satuan })
            root.put("hargaJual", product.hargaJual)

            val requestBody = root.toString().toRequestBody(textPlainMediaType)
            val fullUrl = if (url.contains("?")) "$url&action=add_product" else "$url?action=add_product"

            val request = Request.Builder()
                .url(fullUrl)
                .post(requestBody)
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IOException("Server error HTTP ${response.code}"))
                }
                val bodyString = response.body?.string().orEmpty()
                val json = JSONObject(bodyString)
                if (!json.optBoolean("success", false)) {
                    val msg = json.optString("message", "Gagal menambah produk di spreadsheet")
                    return@withContext Result.failure(IOException(msg))
                }
                val serverId = json.optString("id", "").ifBlank { product.id }
                Result.success(serverId)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun syncMissingProducts(url: String, missingProducts: List<Product>): Result<Pair<Int, String>> = withContext(Dispatchers.IO) {
        if (url.isBlank()) {
            return@withContext Result.failure(IOException("URL Spreadsheet belum diatur"))
        }
        if (missingProducts.isEmpty()) {
            return@withContext Result.success(Pair(0, "Semua produk sudah lengkap di Google Spreadsheet."))
        }

        try {
            val itemsArray = JSONArray()
            missingProducts.forEach { prod ->
                val obj = JSONObject()
                obj.put("kategori", prod.kategori)
                obj.put("namaProduk", prod.namaProduk)
                obj.put("satuan", prod.satuanAsli.ifBlank { prod.satuan })
                obj.put("satuanAsli", prod.satuanAsli.ifBlank { prod.satuan })
                obj.put("hargaJual", prod.hargaJual)
                obj.put("catatan", prod.catatan.ifBlank { "Sinkron katalog otomatis" })
                itemsArray.put(obj)
            }

            val root = JSONObject()
            root.put("action", "sync_missing_products")
            root.put("products", itemsArray)

            val requestBody = root.toString().toRequestBody(textPlainMediaType)
            val fullUrl = if (url.contains("?")) "$url&action=sync_missing_products" else "$url?action=sync_missing_products"
            val request = Request.Builder()
                .url(fullUrl)
                .post(requestBody)
                .build()

            var fallbackNeeded = false
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val bodyString = response.body?.string().orEmpty()
                    val json = runCatching { JSONObject(bodyString) }.getOrNull()
                    if (json != null && json.optBoolean("success", false)) {
                        val added = json.optInt("addedCount", 0)
                        val msg = json.optString(
                            "message",
                            "Berhasil melengkapi $added produk ke Google Spreadsheet."
                        )
                        return@withContext Result.success(Pair(added, msg))
                    } else {
                        fallbackNeeded = true
                    }
                } else {
                    fallbackNeeded = true
                }
            }

            if (fallbackNeeded) {
                var addedCount = 0
                for (prod in missingProducts) {
                    val r = addProduct(url, prod)
                    if (r.isSuccess) addedCount++
                }
                val msg = "Berhasil menambahkan $addedCount dari ${missingProducts.size} produk ke Google Spreadsheet."
                return@withContext Result.success(Pair(addedCount, msg))
            }

            Result.failure(IOException("Gagal menyinkronkan katalog ke Spreadsheet"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteProduct(url: String, product: Product): Result<Unit> = withContext(Dispatchers.IO) {
        if (url.isBlank()) {
            return@withContext Result.success(Unit) // Offline / local only
        }

        try {
            val root = JSONObject()
            root.put("action", "delete_product")
            root.put("id", product.id)
            root.put("kategori", product.kategori)
            root.put("namaProduk", product.namaProduk)

            val requestBody = root.toString().toRequestBody(textPlainMediaType)
            val fullUrl = if (url.contains("?")) "$url&action=delete_product" else "$url?action=delete_product"

            val request = Request.Builder()
                .url(fullUrl)
                .post(requestBody)
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IOException("Server error HTTP ${response.code}"))
                }
                val bodyString = response.body?.string().orEmpty()
                val json = JSONObject(bodyString)
                if (!json.optBoolean("success", false)) {
                    val msg = json.optString("message", "Gagal menghapus produk di spreadsheet")
                    return@withContext Result.failure(IOException(msg))
                }
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

